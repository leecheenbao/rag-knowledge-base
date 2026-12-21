package com.paul.rag.retrieval;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import com.paul.rag.ingest.DocumentIngestionService;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 關鍵字檢索，補向量檢索的弱點：專有名詞、產品名、代碼（例如 Zookeeper、Swagger）
 * 在 embedding 中的語意很弱，問題提到它們時向量分數常常過不了門檻。
 *
 * <p>PostgreSQL 內建全文檢索不會切中文，pg_trgm 以三個字為單位，二字詞（例如「晶華」）比不到。
 * 這裡沿用 Lucene CJKAnalyzer 的做法：中文切成二字詞、英文與數字保留整個單字，
 * 以 BM25 的 IDF 加權（越少片段出現的詞越重要），用 ILIKE 比對。
 * 片段數量少時足夠；資料量大時應改用 Elasticsearch / OpenSearch 搭配中文分詞器。
 */
public class KeywordSearch {

    private static final Pattern ASCII_WORD = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+#-]*");
    private static final Pattern CJK_RUN = Pattern.compile("[\\u4e00-\\u9fff]{2,}");
    /** 用不會出現在詞裡的字元串接，交給 PostgreSQL 的 string_to_array 拆回陣列，參數仍走綁定。 */
    private static final String SEP = "\u001f";

    private static final String IDF = "ln(1 + (n.n - df.df + 0.5) / (df.df + 0.5))";
    private static final String DF = """
            with terms(t) as (select unnest(string_to_array(?, E'\\x1f'))),
                 n as (select count(*)::float n from vector_store),
                 df as (select t, count(v.id)::float df from terms
                        left join vector_store v on v.content ilike '%' || t || '%' group by t)
            """;

    private final JdbcTemplate jdbc;
    private final double rareTermMinIdf;

    public KeywordSearch(@Qualifier("vectorDataSource") DataSource vectorDataSource, double rareTermMinIdf) {
        this.jdbc = new JdbcTemplate(vectorDataSource);
        this.rareTermMinIdf = rareTermMinIdf;
    }

    /** 中文二字詞＋英文單字（小寫），與 eval/retrieval_eval.py 的 keyword_terms 一致。 */
    static List<String> terms(String text) {
        Set<String> terms = new TreeSet<>();
        Matcher ascii = ASCII_WORD.matcher(text);
        while (ascii.find()) {
            if (ascii.group().length() >= 2) {
                terms.add(ascii.group().toLowerCase(Locale.ROOT));
            }
        }
        Matcher cjk = CJK_RUN.matcher(text);
        while (cjk.find()) {
            String run = cjk.group();
            for (int i = 0; i + 2 <= run.length(); i++) {
                terms.add(run.substring(i, i + 2));
            }
        }
        return List.copyOf(terms);
    }

    /** 依關鍵字分數（各命中詞的 IDF 總和）由高到低。 */
    public List<Document> search(String query, int topK) {
        List<String> terms = terms(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        return jdbc.query(DF + """
                        select v.id::text id, v.content, v.metadata->>'source' source,
                               v.metadata->>'documentId' document_id, sum(%s) score
                        from vector_store v
                        join df on df.df > 0 and v.content ilike '%%' || df.t || '%%'
                        cross join n
                        group by v.id, v.content, v.metadata->>'source', v.metadata->>'documentId'   -- metadata 是 json 型別，不能直接 group by
                        order by score desc limit ?
                        """.formatted(IDF),
                (rs, i) -> Document.builder()
                        .id(rs.getString("id"))
                        .text(rs.getString("content"))
                        .metadata(Map.of(
                                DocumentIngestionService.SOURCE_KEY, rs.getString("source"),
                                DocumentIngestionService.DOCUMENT_ID_KEY, rs.getString("document_id")))
                        .score(rs.getDouble("score"))
                        .build(),
                String.join(SEP, terms), topK);
    }

    /**
     * 問題中「只出現在少數片段」的英文專有名詞或代碼。cross-encoder 對技能清單這類非句子內容打分偏低
     * （例如「接觸過 MongoDB Dubbo Zookeeper」問「誰會用 Zookeeper」只得 0.006），
     * 片段若完整包含這種詞，即使 rerank 分數低也該保留。常見詞（例如 Java）IDF 低，不在此列。
     *
     * @return 判斷片段是否完整包含其中任一詞
     */
    public Predicate<Document> exactRareTermMatch(String query) {
        List<String> ascii = terms(query).stream().filter(t -> t.chars().allMatch(c -> c < 128)).toList();
        if (ascii.isEmpty()) {
            return doc -> false;
        }
        List<String> rare = jdbc.queryForList(DF + "select df.t from df cross join n where df.df > 0 and " + IDF + " >= ?",
                String.class, String.join(SEP, ascii), rareTermMinIdf);
        return doc -> rare.stream().anyMatch(t -> doc.getText().toLowerCase(Locale.ROOT).contains(t));
    }
}
