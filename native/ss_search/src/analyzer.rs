use std::str::CharIndices;
use tantivy::tokenizer::{
    AsciiFoldingFilter, LowerCaser, TextAnalyzer, Token, TokenStream, Tokenizer,
};

pub const TOKENIZER_NAME: &str = "samesame_unicode";

/// Tokenizes Unicode words while keeping Indic matras/virama and Latin combining diacritics
/// attached to their base word, and recording UTF-8 byte offsets.
#[derive(Clone, Default)]
pub struct UnicodeWordTokenizer {
    token: Token,
}

pub struct UnicodeWordTokenStream<'a> {
    text: &'a str,
    chars: CharIndices<'a>,
    token: &'a mut Token,
}

impl Tokenizer for UnicodeWordTokenizer {
    type TokenStream<'a> = UnicodeWordTokenStream<'a>;

    fn token_stream<'a>(&'a mut self, text: &'a str) -> UnicodeWordTokenStream<'a> {
        self.token.reset();
        UnicodeWordTokenStream {
            text,
            chars: text.char_indices(),
            token: &mut self.token,
        }
    }
}

impl UnicodeWordTokenStream<'_> {
    fn search_token_end(&mut self) -> usize {
        for (offset, c) in &mut self.chars {
            if !is_word_continuation(c) {
                return offset;
            }
        }
        self.text.len()
    }
}

impl TokenStream for UnicodeWordTokenStream<'_> {
    fn advance(&mut self) -> bool {
        self.token.text.clear();
        self.token.position = self.token.position.wrapping_add(1);
        while let Some((offset_from, c)) = self.chars.next() {
            if c.is_alphanumeric() {
                let offset_to = self.search_token_end();
                self.token.offset_from = offset_from;
                self.token.offset_to = offset_to;
                self.token.text.push_str(&self.text[offset_from..offset_to]);
                return true;
            }
        }
        false
    }

    fn token(&self) -> &Token {
        self.token
    }

    fn token_mut(&mut self) -> &mut Token {
        self.token
    }
}

#[inline]
fn is_word_continuation(c: char) -> bool {
    c.is_alphanumeric() || is_combining_mark(c)
}

#[inline]
fn is_combining_mark(c: char) -> bool {
    let cp = c as u32;
    matches!(
        cp,
        0x0300..=0x036F // Combining Diacritical Marks (Latin)
            | 0x0483..=0x0489 // Cyrillic combining
            | 0x0591..=0x05BD
            | 0x05BF
            | 0x05C1..=0x05C2
            | 0x05C4..=0x05C5
            | 0x05C7
            | 0x0610..=0x061A
            | 0x064B..=0x065F
            | 0x0670
            | 0x06D6..=0x06ED
            | 0x0900..=0x0963 // Devanagari signs, vowel matras, nukta, virama (excludes danda 0964..0965)
            | 0x0981..=0x09E3 // Bengali
            | 0x0A01..=0x0A51 // Gurmukhi
            | 0x0A81..=0x0AE3 // Gujarati
            | 0x0B01..=0x0B63 // Oriya
            | 0x0B82..=0x0BCD // Tamil
            | 0x0C00..=0x0C63 // Telugu
            | 0x0C81..=0x0CE3 // Kannada
            | 0x0D00..=0x0D63 // Malayalam
            | 0x0D81..=0x0DDF // Sinhala
            | 0x0E31
            | 0x0E34..=0x0E3A
            | 0x0E47..=0x0E4E
            | 0x1AB0..=0x1AFF
            | 0x1DC0..=0x1DFF
            | 0x20D0..=0x20FF
            | 0x3099..=0x309A
            | 0xFE20..=0xFE2F
    )
}

pub fn build_analyzer() -> TextAnalyzer {
    TextAnalyzer::builder(UnicodeWordTokenizer::default())
        .filter(LowerCaser)
        .filter(AsciiFoldingFilter)
        .build()
}

/// Tokenizes `text` into `(normalized_term, utf8_offset_from, utf8_offset_to)`.
pub fn analyze_spans(analyzer: &mut TextAnalyzer, text: &str) -> Vec<(String, usize, usize)> {
    let mut out = Vec::new();
    let mut stream = analyzer.token_stream(text);
    while let Some(tok) = stream.next() {
        if !tok.text.is_empty() {
            out.push((tok.text.clone(), tok.offset_from, tok.offset_to));
        }
    }
    out
}

/// Converts sorted UTF-8 `(from, to)` byte ranges into UTF-16 code unit `(start, end)` offsets.
pub fn utf8_ranges_to_utf16(text: &str, byte_ranges: &[(usize, usize)]) -> Vec<(u32, u32)> {
    if byte_ranges.is_empty() {
        return Vec::new();
    }
    let mut result = Vec::with_capacity(byte_ranges.len());
    let mut range_idx = 0usize;
    let mut in_range = false;
    let mut current_start_u16 = 0u32;
    let mut u16_pos = 0u32;

    for (byte_idx, ch) in text.char_indices() {
        while range_idx < byte_ranges.len() {
            let (from, to) = byte_ranges[range_idx];
            if !in_range && byte_idx == from {
                current_start_u16 = u16_pos;
                in_range = true;
            }
            if in_range && byte_idx == to {
                result.push((current_start_u16, u16_pos));
                in_range = false;
                range_idx += 1;
                continue;
            }
            break;
        }
        if range_idx >= byte_ranges.len() {
            break;
        }
        u16_pos += ch.len_utf16() as u32;
    }

    if in_range && range_idx < byte_ranges.len() && byte_ranges[range_idx].1 == text.len() {
        result.push((current_start_u16, u16_pos));
    }
    result
}

/// Exact Levenshtein edit distance <= 1 over Unicode scalar values.
pub fn levenshtein_at_most_one(a: &str, b: &str) -> bool {
    if a.is_ascii() && b.is_ascii() {
        return levenshtein_at_most_one_slice(a.as_bytes(), b.as_bytes());
    }
    let ac: Vec<char> = a.chars().collect();
    let bc: Vec<char> = b.chars().collect();
    levenshtein_at_most_one_slice(&ac, &bc)
}

fn levenshtein_at_most_one_slice<T: PartialEq>(a: &[T], b: &[T]) -> bool {
    let la = a.len();
    let lb = b.len();
    let diff = la as isize - lb as isize;
    if diff > 1 || diff < -1 {
        return false;
    }
    if diff == 0 {
        let mut mismatches = 0usize;
        for i in 0..la {
            if a[i] != b[i] {
                mismatches += 1;
                if mismatches > 1 {
                    return false;
                }
            }
        }
        return true;
    }
    let (shorter, longer) = if la < lb { (a, b) } else { (b, a) };
    let mut i = 0usize;
    let mut j = 0usize;
    let mut skipped = false;
    while i < shorter.len() && j < longer.len() {
        if shorter[i] == longer[j] {
            i += 1;
            j += 1;
        } else {
            if skipped {
                return false;
            }
            skipped = true;
            j += 1;
        }
    }
    true
}
