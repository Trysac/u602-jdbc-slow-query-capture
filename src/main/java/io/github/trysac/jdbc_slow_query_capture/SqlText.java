package io.github.trysac.jdbc_slow_query_capture;

import java.util.regex.Pattern;

/** Decides which SQL texts are safe to explain. */
final class SqlText {

  private static final Pattern QUERY =
      Pattern.compile("(?:select|with)\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  private SqlText() {}

  /**
   * Tells whether the text is one query. A semicolon anywhere but at the end counts as a second
   * statement, even inside a string literal, so the answer can be a false "no" but not a false
   * "yes".
   */
  static boolean isSingleSelect(String sql) {
    String body = withoutLeadingComments(sql).stripTrailing();
    if (body.endsWith(";")) {
      body = body.substring(0, body.length() - 1);
    }
    return body.indexOf(';') < 0 && QUERY.matcher(body).matches();
  }

  private static String withoutLeadingComments(String sql) {
    String rest = sql.stripLeading();
    while (rest.startsWith("--") || rest.startsWith("/*")) {
      String close = rest.startsWith("--") ? "\n" : "*/";
      int end = rest.indexOf(close, 2);
      if (end < 0) {
        return "";
      }
      rest = rest.substring(end + close.length()).stripLeading();
    }
    return rest;
  }
}
