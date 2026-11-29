use std::collections::HashSet;
use std::fs;
use std::path::Path;
use std::sync::Mutex;

use tantivy::collector::TopDocs;
use tantivy::query::{BooleanQuery, BoostQuery, DisjunctionMaxQuery, FuzzyTermQuery, Occur, Query, TermQuery};
use tantivy::schema::{
    Field, IndexRecordOption, Schema, TextFieldIndexing, TextOptions, Value, FAST, INDEXED, STORED, STRING,
};
use tantivy::tokenizer::TextAnalyzer;
use tantivy::{doc, Index, IndexReader, IndexWriter, ReloadPolicy, TantivyDocument, Term};

use crate::analyzer::{
    analyze_spans, build_analyzer, levenshtein_at_most_one, utf8_ranges_to_utf16, TOKENIZER_NAME,
};

const WRITER_HEAP_BYTES: usize = 16_000_000;
const TITLE_WEIGHT: f32 = 2.0;
const BODY_WEIGHT: f32 = 1.0;
const EXACT_BOOST: f32 = 3.0;
const PREFIX_BOOST: f32 = 1.5;
const FUZZY_BOOST: f32 = 0.5;
const TIE_BREAKER: f32 = 0.1;
const FUZZY_MIN_TERM_LEN: usize = 4;
// levenshtein_automata limits DFA size; guard extraordinarily long tokens.
const FUZZY_MAX_TERM_LEN: usize = 48;

#[derive(Debug, Clone)]
pub struct SearchDocInput {
    pub note_id: String,
    pub title: String,
    pub body: String,
    pub checklist: String,
    pub pdf_text: String,
    pub modified_at_millis: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FieldHighlight {
    pub field_id: u8,
    pub ranges: Vec<(u32, u32)>,
}

#[derive(Debug, Clone)]
pub struct SearchHit {
    pub note_id: String,
    pub score: f32,
    pub modified_at_millis: i64,
    pub highlights: Vec<FieldHighlight>,
}

#[derive(Clone, Copy)]
struct SchemaFields {
    note_id: Field,
    title: Field,
    body: Field,
    checklist: Field,
    pdf_text: Field,
    modified_at: Field,
}

struct EngineInner {
    writer: IndexWriter<TantivyDocument>,
    reader: IndexReader,
    analyzer: TextAnalyzer,
    dirty: bool,
}

pub struct SearchEngine {
    fields: SchemaFields,
    inner: Mutex<EngineInner>,
}

impl SearchEngine {
    pub fn open_or_create(dir: &Path) -> tantivy::Result<Self> {
        let (schema, fields) = build_schema();
        let index = open_or_recreate_index(dir, &schema)?;
        index.tokenizers().register(TOKENIZER_NAME, build_analyzer());

        let writer = index.writer_with_num_threads(1, WRITER_HEAP_BYTES)?;
        let reader = index
            .reader_builder()
            .reload_policy(ReloadPolicy::Manual)
            .try_into()?;

        Ok(Self {
            fields,
            inner: Mutex::new(EngineInner {
                writer,
                reader,
                analyzer: build_analyzer(),
                dirty: false,
            }),
        })
    }

    pub fn upsert(&self, doc: SearchDocInput) -> tantivy::Result<()> {
        let mut guard = self.inner.lock().expect("search engine mutex poisoned");
        let term = Term::from_field_text(self.fields.note_id, &doc.note_id);
        guard.writer.delete_term(term);
        guard.writer.add_document(doc!(
            self.fields.note_id => doc.note_id,
            self.fields.title => doc.title,
            self.fields.body => doc.body,
            self.fields.checklist => doc.checklist,
            self.fields.pdf_text => doc.pdf_text,
            self.fields.modified_at => doc.modified_at_millis,
        ))?;
        guard.dirty = true;
        Ok(())
    }

    pub fn delete(&self, note_id: &str) -> tantivy::Result<()> {
        let mut guard = self.inner.lock().expect("search engine mutex poisoned");
        let term = Term::from_field_text(self.fields.note_id, note_id);
        guard.writer.delete_term(term);
        guard.dirty = true;
        Ok(())
    }

    pub fn clear(&self) -> tantivy::Result<()> {
        let mut guard = self.inner.lock().expect("search engine mutex poisoned");
        guard.writer.delete_all_documents()?;
        guard.writer.commit()?;
        guard.reader.reload()?;
        guard.dirty = false;
        Ok(())
    }

    pub fn search(&self, query: &str, limit: usize) -> tantivy::Result<Vec<SearchHit>> {
        if limit == 0 || query.trim().is_empty() {
            return Ok(Vec::new());
        }

        let mut guard = self.inner.lock().expect("search engine mutex poisoned");
        let query_terms = extract_distinct_query_terms(&mut guard.analyzer, query);
        if query_terms.is_empty() {
            return Ok(Vec::new());
        }

        if guard.dirty {
            guard.writer.commit()?;
            guard.reader.reload()?;
            guard.dirty = false;
        }

        let root_query = self.build_query(&query_terms);
        let searcher = guard.reader.searcher();
        let top_docs = searcher.search(&root_query, &TopDocs::with_limit(limit).order_by_score())?;

        let query_with_len: Vec<(&str, usize)> = query_terms
            .iter()
            .map(|q| (q.as_str(), q.chars().count()))
            .collect();

        let text_fields = [
            (0u8, self.fields.title),
            (1u8, self.fields.body),
            (2u8, self.fields.checklist),
            (3u8, self.fields.pdf_text),
        ];

        let mut hits = Vec::with_capacity(top_docs.len());
        for (score, doc_addr) in top_docs {
            let doc: TantivyDocument = searcher.doc(doc_addr)?;
            let note_id = doc
                .get_first(self.fields.note_id)
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();
            let modified_at_millis = doc
                .get_first(self.fields.modified_at)
                .and_then(|v| v.as_i64())
                .unwrap_or(0);

            let mut highlights = Vec::new();
            for (field_id, field) in text_fields {
                let text = doc
                    .get_first(field)
                    .and_then(|v| v.as_str())
                    .unwrap_or_default();
                if text.is_empty() {
                    continue;
                }
                let spans = analyze_spans(&mut guard.analyzer, text);
                let mut matched_bytes = Vec::new();
                for (norm, from, to) in spans {
                    if matches_any_query_term(&norm, &query_with_len) {
                        matched_bytes.push((from, to));
                    }
                }
                if !matched_bytes.is_empty() {
                    let utf16_ranges = utf8_ranges_to_utf16(text, &matched_bytes);
                    if !utf16_ranges.is_empty() {
                        highlights.push(FieldHighlight {
                            field_id,
                            ranges: utf16_ranges,
                        });
                    }
                }
            }

            hits.push(SearchHit {
                note_id,
                score,
                modified_at_millis,
                highlights,
            });
        }

        hits.sort_by(|a, b| {
            b.score
                .total_cmp(&a.score)
                .then_with(|| b.modified_at_millis.cmp(&a.modified_at_millis))
                .then_with(|| a.note_id.cmp(&b.note_id))
        });

        Ok(hits)
    }

    pub fn flush(&self) -> tantivy::Result<()> {
        let mut guard = self.inner.lock().expect("search engine mutex poisoned");
        if guard.dirty {
            guard.writer.commit()?;
            guard.reader.reload()?;
            guard.dirty = false;
        }
        Ok(())
    }

    fn build_query(&self, query_terms: &[String]) -> Box<dyn Query> {
        let weighted_fields = [
            (self.fields.title, TITLE_WEIGHT),
            (self.fields.body, BODY_WEIGHT),
            (self.fields.checklist, BODY_WEIGHT),
            (self.fields.pdf_text, BODY_WEIGHT),
        ];

        let mut must_clauses: Vec<(Occur, Box<dyn Query>)> = Vec::with_capacity(query_terms.len());
        for q in query_terms {
            let q_char_len = q.chars().count();
            let mut field_disjuncts: Vec<Box<dyn Query>> = Vec::with_capacity(weighted_fields.len());

            for (field, field_weight) in weighted_fields {
                let term = Term::from_field_text(field, q);
                let mut should_clauses: Vec<(Occur, Box<dyn Query>)> = Vec::with_capacity(3);

                let exact = BoostQuery::new(
                    Box::new(TermQuery::new(term.clone(), IndexRecordOption::WithFreqs)),
                    EXACT_BOOST * field_weight,
                );
                should_clauses.push((Occur::Should, Box::new(exact)));

                let prefix = BoostQuery::new(
                    Box::new(FuzzyTermQuery::new_prefix(term.clone(), 0, false)),
                    PREFIX_BOOST * field_weight,
                );
                should_clauses.push((Occur::Should, Box::new(prefix)));

                if (FUZZY_MIN_TERM_LEN..=FUZZY_MAX_TERM_LEN).contains(&q_char_len) {
                    let fuzzy = FuzzyTermQuery::new(term, 1, false);
                    if fuzzy.automaton().is_ok() {
                        should_clauses.push((
                            Occur::Should,
                            Box::new(BoostQuery::new(Box::new(fuzzy), FUZZY_BOOST * field_weight)),
                        ));
                    }
                }

                field_disjuncts.push(Box::new(BooleanQuery::new(should_clauses)));
            }

            let per_term_dismax = DisjunctionMaxQuery::with_tie_breaker(field_disjuncts, TIE_BREAKER);
            must_clauses.push((Occur::Must, Box::new(per_term_dismax)));
        }

        Box::new(BooleanQuery::new(must_clauses))
    }
}

fn build_schema() -> (Schema, SchemaFields) {
    let mut builder = Schema::builder();
    let text_indexing = TextFieldIndexing::default()
        .set_tokenizer(TOKENIZER_NAME)
        .set_index_option(IndexRecordOption::WithFreqs);
    let text_opts = TextOptions::default()
        .set_indexing_options(text_indexing)
        .set_stored();

    let note_id = builder.add_text_field("note_id", STRING | STORED);
    let title = builder.add_text_field("title", text_opts.clone());
    let body = builder.add_text_field("body", text_opts.clone());
    let checklist = builder.add_text_field("checklist", text_opts.clone());
    let pdf_text = builder.add_text_field("pdf_text", text_opts);
    let modified_at = builder.add_i64_field("modified_at", INDEXED | FAST | STORED);

    let schema = builder.build();
    let fields = SchemaFields {
        note_id,
        title,
        body,
        checklist,
        pdf_text,
        modified_at,
    };
    (schema, fields)
}

fn open_or_recreate_index(dir: &Path, expected_schema: &Schema) -> tantivy::Result<Index> {
    if dir.join("meta.json").is_file() {
        if let Ok(existing) = Index::open_in_dir(dir) {
            if existing.schema() == *expected_schema {
                return Ok(existing);
            }
        }
        // Cache index was incompatible or corrupted; wipe and rebuild cleanly.
        let _ = fs::remove_dir_all(dir);
    }
    fs::create_dir_all(dir)?;
    Index::create_in_dir(dir, expected_schema.clone())
}

fn extract_distinct_query_terms(analyzer: &mut TextAnalyzer, query: &str) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for (norm, _, _) in analyze_spans(analyzer, query) {
        if seen.insert(norm.clone()) {
            out.push(norm);
        }
    }
    out
}

fn matches_any_query_term(token: &str, query_terms: &[(&str, usize)]) -> bool {
    for (q, q_char_len) in query_terms {
        if token.starts_with(q) {
            return true;
        }
        if *q_char_len >= FUZZY_MIN_TERM_LEN && levenshtein_at_most_one(q, token) {
            return true;
        }
    }
    false
}

/// Serializes search hits into a compact big-endian binary buffer for JNI transfer.
pub fn encode_hits(hits: &[SearchHit]) -> Vec<u8> {
    let mut buf = Vec::with_capacity(hits.len() * 48 + 4);
    buf.extend_from_slice(&(hits.len() as u32).to_be_bytes());
    for hit in hits {
        let id_bytes = hit.note_id.as_bytes();
        buf.extend_from_slice(&(id_bytes.len() as u32).to_be_bytes());
        buf.extend_from_slice(id_bytes);
        buf.extend_from_slice(&hit.score.to_be_bytes());
        buf.extend_from_slice(&(hit.highlights.len() as u32).to_be_bytes());
        for hl in &hit.highlights {
            buf.push(hl.field_id);
            buf.extend_from_slice(&(hl.ranges.len() as u32).to_be_bytes());
            for &(start, end) in &hl.ranges {
                buf.extend_from_slice(&start.to_be_bytes());
                buf.extend_from_slice(&end.to_be_bytes());
            }
        }
    }
    buf
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;
    use std::time::{SystemTime, UNIX_EPOCH};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(prefix: &str) -> Self {
            let nanos = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos();
            let path = std::env::temp_dir().join(format!("{prefix}_{}_{nanos}", std::process::id()));
            fs::create_dir_all(&path).unwrap();
            Self(path)
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn doc(id: &str, title: &str, body: &str) -> SearchDocInput {
        SearchDocInput {
            note_id: id.to_string(),
            title: title.to_string(),
            body: body.to_string(),
            checklist: String::new(),
            pdf_text: String::new(),
            modified_at_millis: 1,
        }
    }

    #[test]
    fn upsert_update_delete_clear_and_reopen() {
        let tmp = TempDir::new("ss_search_crud");
        {
            let engine = SearchEngine::open_or_create(&tmp.0).unwrap();
            engine.upsert(doc("n1", "Grocery", "Buy milk")).unwrap();
            assert_eq!(
                engine.search("milk", 10).unwrap().iter().map(|h| h.note_id.as_str()).collect::<Vec<_>>(),
                vec!["n1"]
            );

            engine.upsert(doc("n1", "Grocery", "Buy coffee")).unwrap();
            assert!(engine.search("milk", 10).unwrap().is_empty());
            assert_eq!(engine.search("coffee", 10).unwrap().len(), 1);
            engine.flush().unwrap();
        }
        // Reopening persisted directory finds the indexed note.
        {
            let reopened = SearchEngine::open_or_create(&tmp.0).unwrap();
            assert_eq!(reopened.search("coffee", 10).unwrap().len(), 1);
            reopened.delete("n1").unwrap();
            assert!(reopened.search("coffee", 10).unwrap().is_empty());
            reopened.upsert(doc("n2", "Alpha", "Beta")).unwrap();
            assert_eq!(reopened.search("alpha", 10).unwrap().len(), 1);
            reopened.clear().unwrap();
            assert!(reopened.search("alpha", 10).unwrap().is_empty());
        }
    }

    #[test]
    fn prefix_fuzzy_title_boost_and_unicode_highlights() {
        let tmp = TempDir::new("ss_search_features");
        let engine = SearchEngine::open_or_create(&tmp.0).unwrap();

        engine
            .upsert(doc("body", "Notes", "kubernetes cluster setup"))
            .unwrap();
        engine
            .upsert(doc("title", "Kubernetes", "cluster setup"))
            .unwrap();
        engine
            .upsert(doc("hi", "हिंदी व्याकरण", "मेरा नमस्ते नोट"))
            .unwrap();
        engine
            .upsert(doc("lat", "Café Résumé", "Crème naïve façade"))
            .unwrap();

        let ranked = engine.search("kubernetes", 10).unwrap();
        assert_eq!(
            ranked.iter().map(|h| h.note_id.as_str()).collect::<Vec<_>>(),
            vec!["title", "body"]
        );
        assert!(ranked[0].score > ranked[1].score);

        // Fuzzy >= 4 chars vs < 4 chars
        assert_eq!(engine.search("kuberntes", 10).unwrap().len(), 2);
        engine.upsert(doc("short", "Pet", "cat")).unwrap();
        assert!(engine.search("bat", 10).unwrap().is_empty());

        // Hindi UTF-16 highlight check: "मेरा नमस्ते नोट"
        // UTF-16 offsets of "नमस्ते": index 5..11 (6 UTF-16 chars)
        let hi = &engine.search("नमस्ती", 10).unwrap()[0];
        assert_eq!(hi.note_id, "hi");
        assert_eq!(hi.highlights[0].field_id, 1);
        assert_eq!(hi.highlights[0].ranges, vec![(5, 11)]);

        // Accented Latin UTF-16 highlight check: "Café Résumé" -> "Café" is 0..4
        let lat = &engine.search("cafe", 10).unwrap()[0];
        assert_eq!(lat.note_id, "lat");
        assert_eq!(lat.highlights[0].field_id, 0);
        assert_eq!(lat.highlights[0].ranges, vec![(0, 4)]);
    }
}
