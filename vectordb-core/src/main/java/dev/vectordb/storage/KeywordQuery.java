package dev.vectordb.storage;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns free text into an FTS5 query (ADR-0006): each term becomes a quoted string, and the terms
 * are joined with {@code OR}, so a record matches any term and BM25 ranks the matches. Quoting
 * makes FTS5 operators and punctuation in user text literal, so no user text is a syntax error.
 *
 * <p>Terms are split as the {@code unicode61} tokenizer splits them by default: a term is a run of
 * characters in the Unicode categories {@code L*}, {@code N*}, and {@code Co}. FTS5 tokenizes the
 * quoted term again, with case folding and diacritics removed.
 */
final class KeywordQuery {

  private KeywordQuery() {}

  /** The FTS5 query for {@code text}, or an empty string when it has no term. */
  static String toFts5(String text) {
    return toFts5(terms(text));
  }

  /** The FTS5 query that matches any of {@code terms}, or an empty string when there is none. */
  static String toFts5(List<String> terms) {
    StringBuilder q = new StringBuilder();
    for (String t : terms) {
      if (!q.isEmpty()) {
        q.append(" OR ");
      }
      q.append('"').append(t.replace("\"", "\"\"")).append('"');
    }
    return q.toString();
  }

  /**
   * The terms of {@code text}, in order. A repeated term stays repeated: FTS5 adds the score of
   * each phrase of the query, so the repetition is part of the score.
   */
  static List<String> terms(String text) {
    List<String> terms = new ArrayList<>();
    StringBuilder term = new StringBuilder();
    text.codePoints()
        .forEach(cp -> {
          if (isTokenChar(cp)) {
            term.appendCodePoint(cp);
          } else if (!term.isEmpty()) {
            terms.add(term.toString());
            term.setLength(0);
          }
        });
    if (!term.isEmpty()) {
      terms.add(term.toString());
    }
    return terms;
  }

  /**
   * The index form of a term, as {@code unicode61} with {@code remove_diacritics 2} stores it in
   * most cases: lowercase, without diacritics. It is used only to look up how many records contain
   * the term; a term whose form differs is not found and is kept in the query.
   */
  static String fold(String term) {
    String decomposed = Normalizer.normalize(term, Normalizer.Form.NFD);
    StringBuilder out = new StringBuilder(decomposed.length());
    decomposed
        .codePoints()
        .filter(cp -> Character.getType(cp) != Character.NON_SPACING_MARK)
        .forEach(out::appendCodePoint);
    return out.toString().toLowerCase(Locale.ROOT);
  }

  /** The default token categories of {@code unicode61}: {@code L* N* Co}. */
  private static boolean isTokenChar(int cp) {
    return switch (Character.getType(cp)) {
      case Character.UPPERCASE_LETTER,
          Character.LOWERCASE_LETTER,
          Character.TITLECASE_LETTER,
          Character.MODIFIER_LETTER,
          Character.OTHER_LETTER,
          Character.DECIMAL_DIGIT_NUMBER,
          Character.LETTER_NUMBER,
          Character.OTHER_NUMBER,
          Character.PRIVATE_USE ->
          true;
      default -> false;
    };
  }
}
