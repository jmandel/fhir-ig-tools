package org.hl7.fhir.jekyll.kramdown;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Post-parse AST sanitizer implementing {@link MarkdownSafety} over the Kramdown {@link Element}
 * tree (covering both Markdown/Kramdown DSL output and raw HTML embedded in Markdown).
 *
 * <p>Runs between {@link KramdownParser}/{@link GfmParser} and {@link HtmlConverter}:
 * <ul>
 *   <li>In {@link MarkdownSafety.Mode#WARN}: detects and reports findings without mutating the AST.</li>
 *   <li>In {@link MarkdownSafety.Mode#STRIP} / {@link MarkdownSafety.Mode#STRIP_WARN}: strips or
 *       neutralizes unsafe elements/attributes/extensions (and reports findings in {@code STRIP_WARN}).</li>
 *   <li>In {@link MarkdownSafety.Mode#ERROR}: throws {@link KramdownError} on the first finding.</li>
 * </ul>
 */
final class KramdownSanitizer {

  private static final Pattern HTML_ENTITY_DECODE = Pattern.compile(
      "&(?:#[xX]([0-9a-fA-F]+);?|#([0-9]+);?|([a-zA-Z][a-zA-Z0-9]+);)");
  private static final Pattern SAFE_DATA_IMAGE_RE = Pattern.compile(
      "^data:image/(?:png|jpeg|jpg|gif|webp);base64,[A-Za-z0-9+/=]+$", Pattern.CASE_INSENSITIVE);
  private static final Pattern CSS_COMMENT_RE = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
  private static final Pattern CSS_ESCAPE_RE = Pattern.compile("\\\\([0-9a-fA-F]{1,6})[ \\t\\r\\n\\f]?|\\\\([^\\r\\n\\f])");
  private static final Pattern DANGEROUS_CSS_RE = Pattern.compile(
      "(?:expression\\s*\\(|javascript\\s*:|vbscript\\s*:|data\\s*:|behavior\\s*:|-moz-binding\\s*:|@import\\b)",
      Pattern.CASE_INSENSITIVE);
  private static final Pattern UNSAFE_HTML_COMMENT_RE = Pattern.compile("--!>|<!--\\s*\\[if", Pattern.CASE_INSENSITIVE);

  /** HTML5 named entities for ASCII punctuation/control chars absent from kramdown's XML entity table. */
  private static final Map<String, String> HTML5_ASCII_ENTITIES = Map.ofEntries(
      Map.entry("colon", ":"),
      Map.entry("tab", "\t"),
      Map.entry("newline", "\n"),
      Map.entry("sol", "/"),
      Map.entry("bsol", "\\"),
      Map.entry("lpar", "("),
      Map.entry("rpar", ")"),
      Map.entry("semi", ";"),
      Map.entry("comma", ","),
      Map.entry("period", "."),
      Map.entry("quest", "?"),
      Map.entry("num", "#"),
      Map.entry("excl", "!"),
      Map.entry("equals", "="),
      Map.entry("plus", "+"),
      Map.entry("hyphen", "-"),
      Map.entry("lowbar", "_"),
      Map.entry("percnt", "%"),
      Map.entry("commat", "@"),
      Map.entry("ast", "*"),
      Map.entry("dollar", "$"),
      Map.entry("amp", "&"),
      Map.entry("lt", "<"),
      Map.entry("gt", ">"),
      Map.entry("quot", "\""),
      Map.entry("apos", "'")
  );

  private final MarkdownSafety safety;
  private final Map<String, Object> options;
  private final List<String> findings;
  private final IdentityHashMap<Element, Boolean> visited = new IdentityHashMap<>();

  private KramdownSanitizer(MarkdownSafety safety, Map<String, Object> options, List<String> findings) {
    this.safety = safety;
    this.options = options;
    this.findings = findings;
  }

  /** Applies {@code safety} to {@code root} (no-op when {@link MarkdownSafety#isEnabled()} is false). */
  @SuppressWarnings("unchecked")
  static void apply(Element root, Map<String, Object> options, MarkdownSafety safety, List<String> findingsOut) {
    if (safety == null || !safety.isEnabled()) {
      return;
    }
    KramdownSanitizer s = new KramdownSanitizer(safety, options, findingsOut);
    s.checkFootnoteOptions(root);
    s.sanitizeAbbrevAttrs(root);
    s.walkChildren(root);
  }

  private void record(String message, Element el) {
    Object loc = el == null ? null : el.opt("location");
    String full = loc != null ? message + " (line " + loc + ")" : message;
    if (safety.mode().isError()) {
      throw new KramdownError("Unsafe markdown content: " + full);
    }
    if (safety.mode().warns() && findings != null) {
      findings.add(full);
    }
  }

  private void checkFootnoteOptions(Element root) {
    Object fc = root.opt("footnote_count");
    if (!(fc instanceof Number) || ((Number) fc).intValue() <= 0) {
      return;
    }
    Object prefix = options.get("footnote_prefix");
    if (prefix != null) {
      String p = prefix.toString();
      if (p.indexOf('"') >= 0 || p.indexOf('\'') >= 0 || p.indexOf('<') >= 0 || p.indexOf('>') >= 0) {
        record("unsafe characters in option 'footnote_prefix'", root);
      }
    }
    Object linkText = options.get("footnote_link_text");
    if (linkText != null) {
      String lt = linkText.toString();
      if (lt.indexOf('<') >= 0 || lt.indexOf('>') >= 0) {
        record("unsafe HTML characters in option 'footnote_link_text'", root);
      }
    }
  }

  @SuppressWarnings("unchecked")
  private void sanitizeAbbrevAttrs(Element root) {
    Object raw = root.opt("abbrev_attr");
    if (!(raw instanceof Map)) {
      return;
    }
    Map<String, Object> abbrevAttrs = (Map<String, Object>) raw;
    for (Map.Entry<String, Object> e : abbrevAttrs.entrySet()) {
      if (e.getValue() instanceof Map) {
        sanitizeAttributes((Map<String, Object>) e.getValue(), "abbr", null);
      }
    }
  }

  private void walkChildren(Element parent) {
    if (visited.put(parent, Boolean.TRUE) != null) {
      return;
    }
    boolean strips = safety.mode().strips();
    List<Element> newChildren = strips ? new ArrayList<>(parent.children.size()) : null;

    for (Element child : parent.children) {
      String type = child.type;
      switch (type) {
        case "html_element": {
          String rawName = child.value == null ? "" : child.value.toString();
          String tag = rawName.toLowerCase(Locale.ROOT);
          if (!safety.isElementAllowed(tag)) {
            record("disallowed HTML element <" + tag + ">", child);
            if (strips) {
              if (!MarkdownSafety.dropsSubtreeOnStrip(tag)) {
                walkChildren(child);
                newChildren.addAll(child.children);
              }
              // opaque elements (script, style, iframe, object, embed, ...) drop their entire subtree
              continue;
            }
            // WARN mode: still inspect children for any additional findings unless opaque script/style
            if (!"script".equals(tag) && !"style".equals(tag)) {
              walkChildren(child);
            }
          } else {
            if (child.hasAttr()) {
              sanitizeAttributes(child.attr(), tag, child);
            }
            walkChildren(child);
          }
          if (strips) {
            newChildren.add(child);
          }
          break;
        }
        case "raw": {
          if (!safety.allowNomarkdown()) {
            record("disallowed {::nomarkdown} raw HTML extension", child);
            if (strips) {
              continue;
            }
          }
          if (strips) {
            newChildren.add(child);
          }
          break;
        }
        case "xml_pi": {
          record("disallowed XML processing instruction", child);
          if (strips) {
            continue;
          }
          break;
        }
        case "comment": {
          String val = child.value == null ? "" : child.value.toString();
          if (val.contains("-->") || val.contains("--!>")) {
            record("unsafe comment breakout in {::comment}", child);
            if (strips) {
              continue;
            }
          }
          if (strips) {
            newChildren.add(child);
          }
          break;
        }
        case "xml_comment": {
          String val = child.value == null ? "" : child.value.toString();
          if (isUnsafeXmlComment(val)) {
            record("unsafe HTML comment", child);
            if (strips) {
              continue;
            }
          }
          if (strips) {
            newChildren.add(child);
          }
          break;
        }
        default: {
          String elTag = elementTagName(child);
          if (child.hasAttr()) {
            sanitizeAttributes(child.attr(), elTag, child);
          }
          checkConverterInterpolationRisks(child);
          walkChildren(child);
          if (child.value instanceof Element) {
            Element valEl = (Element) child.value;
            if (valEl.hasAttr()) {
              sanitizeAttributes(valEl.attr(), elementTagName(valEl), valEl);
            }
            walkChildren(valEl);
          }
          if (strips) {
            newChildren.add(child);
          }
          break;
        }
      }
    }
    if (strips) {
      parent.children = newChildren;
    }
  }

  /** Checks AST constructs where upstream kramdown interpolates text without HTML-escaping. */
  @SuppressWarnings("unchecked")
  private void checkConverterInterpolationRisks(Element el) {
    if ("p".equals(el.type) && el.children.size() == 1 && "img".equals(el.children.get(0).type)) {
      Element img = el.children.get(0);
      Map<String, Object> ial = (Map<String, Object>) img.opt("ial");
      if (ial != null) {
        List<Object> refs = (List<Object>) ial.get(Element.REFS);
        if (refs != null && refs.contains("standalone")) {
          Object alt = img.attr().get("alt");
          if (alt != null && containsHtmlMeta(alt.toString())) {
            record("unsafe HTML characters in standalone image alt/figcaption", img);
          }
        }
      }
    } else if ("math".equals(el.type)) {
      boolean unescapedInUpstream = options.get("math_engine") == null
          || (el.hasAttr() && !"block".equals(el.opt("category")));
      if (unescapedInUpstream && el.value != null && containsHtmlMeta(el.value.toString())) {
        record("unsafe HTML characters in math content", el);
      }
    } else if ("abbreviation".equals(el.type)) {
      if (el.value != null && containsHtmlMeta(el.value.toString())) {
        record("unsafe HTML characters in abbreviation", el);
      }
    }
  }

  private static boolean containsHtmlMeta(String s) {
    return s.indexOf('<') >= 0 || s.indexOf('>') >= 0;
  }

  private static boolean isUnsafeXmlComment(String val) {
    if (UNSAFE_HTML_COMMENT_RE.matcher(val).find()) {
      return true;
    }
    if (val.startsWith("<!--") && val.endsWith("-->")) {
      String inner = val.substring(4, val.length() - 3);
      return inner.contains("-->") || inner.contains("--!>");
    }
    return false;
  }

  private static String elementTagName(Element el) {
    if ("html_element".equals(el.type)) {
      return el.value == null ? "" : el.value.toString().toLowerCase(Locale.ROOT);
    }
    if ("header".equals(el.type)) {
      Object lvl = el.opt("level");
      return "h" + (lvl == null ? "" : lvl);
    }
    return el.type;
  }

  private void sanitizeAttributes(Map<String, Object> attr, String elTag, Element el) {
    boolean strips = safety.mode().strips();
    Iterator<Map.Entry<String, Object>> it = attr.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, Object> e = it.next();
      String key = e.getKey();
      Object rawVal = e.getValue();
      if (key == null || rawVal == null) {
        continue;
      }
      String k = key.toLowerCase(Locale.ROOT);
      String val = rawVal.toString();

      if (k.startsWith("on")) {
        record("disallowed event handler attribute '" + key + "' on <" + elTag + ">", el);
        if (strips) {
          it.remove();
        }
        continue;
      }

      if (MarkdownSafety.DANGEROUS_ATTRIBUTES.contains(k)) {
        record("disallowed attribute '" + key + "' on <" + elTag + ">", el);
        if (strips) {
          it.remove();
        }
        continue;
      }

      if (MarkdownSafety.URL_ATTRIBUTES.contains(k)) {
        String badReason = checkUrlAttribute(val, elTag, k);
        if (badReason != null) {
          record(badReason + " in attribute '" + key + "' on <" + elTag + ">", el);
          if (strips) {
            it.remove();
          }
        }
        continue;
      }

      if ("srcset".equals(k)) {
        String badReason = checkSrcset(val, elTag);
        if (badReason != null) {
          record(badReason + " in attribute '" + key + "' on <" + elTag + ">", el);
          if (strips) {
            it.remove();
          }
        }
        continue;
      }

      if ("style".equals(k) && !safety.allowDangerousStyles()) {
        if (isDangerousCss(val)) {
          record("disallowed CSS construct in 'style' attribute on <" + elTag + ">", el);
          if (strips) {
            it.remove();
          }
        }
      }
    }
  }

  /**
   * Returns null if {@code rawUrl} is safe for {@code elTag}.{@code attrLower}, otherwise a
   * human-readable reason. Decodes HTML entities and strips control/whitespace characters first
   * to defeat obfuscation like {@code &#106;avascript:} or {@code java&#x09;script:}.
   */
  private String checkUrlAttribute(String rawUrl, String elTag, String attrLower) {
    String decoded = decodeHtmlEntities(rawUrl);
    String stripped = stripControlAndWhitespace(decoded);
    if (stripped.isEmpty()) {
      return null;
    }
    int colon = -1;
    for (int i = 0; i < stripped.length(); i++) {
      char c = stripped.charAt(i);
      if (c == '/' || c == '?' || c == '#') {
        break;
      }
      if (c == ':') {
        colon = i;
        break;
      }
    }
    if (colon < 0) {
      return null; // relative URL, path, query, or #fragment
    }
    String scheme = stripped.substring(0, colon).toLowerCase(Locale.ROOT);
    if ("data".equals(scheme)) {
      if (safety.allowSafeDataImages() && "img".equals(elTag) && "src".equals(attrLower)
          && SAFE_DATA_IMAGE_RE.matcher(stripped).matches()) {
        return null;
      }
      return "disallowed 'data:' URL";
    }
    if (safety.allowedUrlSchemes().contains(scheme)) {
      return null;
    }
    return "disallowed URL scheme '" + scheme + ":'";
  }

  private String checkSrcset(String rawSrcset, String elTag) {
    String decoded = decodeHtmlEntities(rawSrcset);
    // Split candidates; note a data: URI itself contains a comma so catch any data: scheme directly.
    if (stripControlAndWhitespace(decoded).toLowerCase(Locale.ROOT).contains("data:")) {
      return "disallowed 'data:' URL";
    }
    for (String part : decoded.split(",")) {
      String trimmed = part.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      int sp = -1;
      for (int i = 0; i < trimmed.length(); i++) {
        if (Character.isWhitespace(trimmed.charAt(i))) {
          sp = i;
          break;
        }
      }
      String url = sp < 0 ? trimmed : trimmed.substring(0, sp);
      String bad = checkUrlAttribute(url, elTag, "srcset");
      if (bad != null) {
        return bad;
      }
    }
    return null;
  }

  /** Decodes HTML numeric (decimal/hex, with or without trailing ';') and named character references. */
  static String decodeHtmlEntities(String s) {
    if (s.indexOf('&') < 0) {
      return s;
    }
    // Decode up to 2 passes in case of nested/entity-encoded schemes; stop once stable.
    String cur = s;
    for (int pass = 0; pass < 2; pass++) {
      Matcher m = HTML_ENTITY_DECODE.matcher(cur);
      if (!m.find()) {
        break;
      }
      StringBuilder b = new StringBuilder(cur.length());
      int last = 0;
      do {
        b.append(cur, last, m.start());
        String hex = m.group(1);
        String dec = m.group(2);
        String name = m.group(3);
        String repl = null;
        if (hex != null) {
          repl = codePointToString(hex, 16);
        } else if (dec != null) {
          repl = codePointToString(dec, 10);
        } else if (name != null) {
          Entities.Entity ent = Entities.lookup(name);
          if (ent == null) {
            ent = Entities.lookup(name.toLowerCase(Locale.ROOT));
          }
          if (ent != null) {
            repl = ent.chr();
          } else {
            repl = HTML5_ASCII_ENTITIES.get(name.toLowerCase(Locale.ROOT));
          }
        }
        b.append(repl != null ? repl : m.group());
        last = m.end();
      } while (m.find());
      b.append(cur, last, cur.length());
      String next = b.toString();
      if (next.equals(cur)) {
        break;
      }
      cur = next;
    }
    return cur;
  }

  private static String codePointToString(String digits, int radix) {
    try {
      long cp = Long.parseLong(digits, radix);
      if (cp <= 0 || cp > 0x10FFFF) {
        return "";
      }
      return new String(Character.toChars((int) cp));
    } catch (NumberFormatException e) {
      return "";
    }
  }

  private static String stripControlAndWhitespace(String s) {
    StringBuilder b = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c <= 0x20 || c == 0x7F || c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF') {
        continue;
      }
      b.append(c);
    }
    return b.toString();
  }

  private static boolean isDangerousCss(String rawStyle) {
    String s = decodeHtmlEntities(rawStyle);
    s = CSS_COMMENT_RE.matcher(s).replaceAll("");
    // Decode CSS escapes (\6a avascript -> javascript)
    Matcher m = CSS_ESCAPE_RE.matcher(s);
    if (m.find()) {
      StringBuilder b = new StringBuilder(s.length());
      int last = 0;
      do {
        b.append(s, last, m.start());
        String hex = m.group(1);
        if (hex != null) {
          b.append(codePointToString(hex, 16));
        } else {
          b.append(m.group(2));
        }
        last = m.end();
      } while (m.find());
      b.append(s, last, s.length());
      s = b.toString();
    }
    // Strip ASCII control chars (keep spaces so word boundaries like @import work)
    StringBuilder clean = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c < 0x20 || c == 0x7F) {
        continue;
      }
      clean.append(c);
    }
    return DANGEROUS_CSS_RE.matcher(clean).find();
  }
}
