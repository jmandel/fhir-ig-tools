package org.hl7.fhir.jekyll.test.site;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.hl7.fhir.jekyll.Shim;
import org.hl7.fhir.jekyll.ShimException;
import org.hl7.fhir.jekyll.kramdown.Kramdown;
import org.hl7.fhir.jekyll.kramdown.KramdownError;
import org.hl7.fhir.jekyll.kramdown.MarkdownSafety;
import org.hl7.fhir.jekyll.site.Main;

/**
 * Security & policy checks for {@link MarkdownSafety} across Kramdown DSL, raw HTML in Markdown,
 * kramdown extensions, converter interpolations, custom policies, and end-to-end {@link Shim} builds.
 * Exits 1 on the first failure.
 */
public final class KramdownSafetyCheck {
  private static int checks;

  public static void main(String[] args) throws Exception {
    testGrahameVectorsAllModes();
    testUrlSchemeObfuscationAndDataUris();
    testIndirectDslVectors();
    testRawHtmlAndSvgAndCss();
    testKramdownEscapeHatches();
    testCustomPolicies();
    testBenignIgMarkdownZeroFalsePositives();
    testShimEndToEndAndCliResolution();
    System.out.println("KramdownSafetyCheck: " + checks + " checks passed");
  }

  private static void testGrahameVectorsAllModes() {
    String[] inputs = {
        "[x](javascript:alert(1))",
        "[y](z){: onmouseover=\"alert(2)\"}",
        "![i](x){: onerror=\"alert(5)\"}",
        "{: onclick=\"alert(4)\"}\nHello",
        "Hello\n{: onclick=\"alert(4)\"}"
    };
    String[] expectedStripped = {
        "<p><a>x</a></p>\n",
        "<p><a href=\"z\">y</a></p>\n",
        "<p><img src=\"x\" alt=\"i\" /></p>\n",
        "<p>Hello</p>\n",
        "<p>Hello</p>\n"
    };
    String[] expectedRaw = {
        "<p><a href=\"javascript:alert(1)\">x</a></p>\n",
        "<p><a href=\"z\" onmouseover=\"alert(2)\">y</a></p>\n",
        "<p><img src=\"x\" alt=\"i\" onerror=\"alert(5)\" /></p>\n",
        "<p onclick=\"alert(4)\">Hello</p>\n",
        "<p onclick=\"alert(4)\">Hello</p>\n"
    };

    for (int i = 0; i < inputs.length; i++) {
      // OFF: exact Ruby parity, no findings
      List<String> offF = new ArrayList<>();
      String offOut = Kramdown.convert(inputs[i], null, MarkdownSafety.OFF, null, offF);
      check(offOut.equals(expectedRaw[i]) && offF.isEmpty(), "OFF #" + i + ": " + offOut + " findings=" + offF);

      // WARN: unchanged HTML, finding recorded
      List<String> warnF = new ArrayList<>();
      String warnOut = Kramdown.convert(inputs[i], null, MarkdownSafety.WARN, null, warnF);
      check(warnOut.equals(expectedRaw[i]) && warnF.size() == 1, "WARN #" + i + ": " + warnOut + " findings=" + warnF);

      // STRIP: sanitized HTML, no findings
      List<String> stripF = new ArrayList<>();
      String stripOut = Kramdown.convert(inputs[i], null, MarkdownSafety.STRIP, null, stripF);
      check(stripOut.equals(expectedStripped[i]) && stripF.isEmpty(), "STRIP #" + i + ": " + stripOut + " findings=" + stripF);

      // STRIP_WARN: sanitized HTML + finding recorded
      List<String> swF = new ArrayList<>();
      String swOut = Kramdown.convert(inputs[i], null, MarkdownSafety.STRIP_WARN, null, swF);
      check(swOut.equals(expectedStripped[i]) && swF.size() == 1, "STRIP_WARN #" + i + ": " + swOut + " findings=" + swF);

      // ERROR: throws KramdownError
      boolean threw = false;
      try {
        Kramdown.convert(inputs[i], null, MarkdownSafety.ERROR, null, new ArrayList<>());
      } catch (KramdownError e) {
        threw = e.getMessage().contains("Unsafe markdown content");
      }
      check(threw, "ERROR #" + i + " must throw KramdownError");
    }
  }

  private static void testUrlSchemeObfuscationAndDataUris() {
    String[] badLinks = {
        "[x](JaVaScRiPt:alert(1))",
        "[x](   javascript:alert(1))",
        "[x](&#106;avascript:alert(1))",
        "[x](&#x6A;avascript:alert(1))",
        "[x](&#0000106;avascript:alert(1))",
        "[x](&#106avascript:alert(1))",
        "[x](java&#x09;script:alert(1))",
        "[x](java&#x0a;script:alert(1))",
        "[x](javascript&colon;alert(1))",
        "[x](java&Tab;script&colon;alert(1))",
        "[x](java&NewLine;script:alert(1))",
        "[x](vbscript:msgbox(1))",
        "[x](data:text/html,<script>alert(1)</script>)",
        "[x](data:image/png;base64,iVBORw0KGgo=)", // data: not allowed on <a href>
        "[x](file:///etc/passwd)"
    };
    for (String md : badLinks) {
      List<String> f = new ArrayList<>();
      String out = Kramdown.convert(md, null, MarkdownSafety.STRIP_WARN, null, f);
      check(out.equals("<p><a>x</a></p>\n") && !f.isEmpty(), "obfuscated link stripped: " + md + " -> " + out + " f=" + f);
    }

    // SVG data URI on <img> must be blocked, while base64 raster PNG is allowed by default
    List<String> svgF = new ArrayList<>();
    String svgImg = Kramdown.convert("![x](data:image/svg+xml;base64,PHN2Zy8+)", null, MarkdownSafety.STRIP_WARN, null, svgF);
    check(svgImg.equals("<p><img alt=\"x\" /></p>\n") && svgF.size() == 1, "svg data img blocked: " + svgImg);

    List<String> pngF = new ArrayList<>();
    String pngImg = Kramdown.convert("![x](data:image/png;base64,iVBORw0KGgo=)", null, MarkdownSafety.STRIP_WARN, null, pngF);
    check(pngImg.contains("src=\"data:image/png;base64,iVBORw0KGgo=\"") && pngF.isEmpty(), "png data img allowed: " + pngImg);

    // And allowSafeDataImages(false) blocks even raster data images
    MarkdownSafety noData = MarkdownSafety.STRIP_WARN.toBuilder().allowSafeDataImages(false).build();
    List<String> noDataF = new ArrayList<>();
    String noDataOut = Kramdown.convert("![x](data:image/png;base64,iVBORw0KGgo=)", null, noData, null, noDataF);
    check(noDataOut.equals("<p><img alt=\"x\" /></p>\n") && noDataF.size() == 1, "png data img blocked when disabled: " + noDataOut);
  }

  private static void testIndirectDslVectors() {
    // Reference-style link + link-def IAL
    List<String> f = new ArrayList<>();
    String refOut = Kramdown.convert("[click][bad]\n\n[bad]: javascript:alert(1)\n{: onclick=\"alert(2)\"}\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(refOut.trim().equals("<p><a>click</a></p>") && f.size() == 2, "ref link + ial: " + refOut + " f=" + f);

    // ALD reference
    f.clear();
    String aldOut = Kramdown.convert("{:evil: onmouseover=\"alert(1)\" .ok}\n\nHi\n{: evil}\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(aldOut.trim().equals("<p class=\"ok\">Hi</p>") && f.size() == 1, "ALD stripped: " + aldOut + " f=" + f);

    // Footnote body
    f.clear();
    String fnOut = Kramdown.convert("Text[^1].\n\n[^1]: [x](javascript:alert(1)) <script>alert(2)</script>\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(!fnOut.contains("javascript:") && !fnOut.contains("<script") && fnOut.contains("<a>x</a>") && f.size() == 2,
        "footnote body sanitized: " + fnOut + " f=" + f);

    // Abbreviation IAL
    f.clear();
    String abOut = Kramdown.convert("*[FHIR]: Fast\n{: onclick=\"alert(1)\"}\n\nUse FHIR.\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(abOut.contains("<abbr title=\"Fast\">FHIR</abbr>") && !abOut.contains("onclick") && f.size() == 1,
        "abbrev IAL sanitized: " + abOut + " f=" + f);
  }

  private static void testRawHtmlAndSvgAndCss() {
    // Block & inline script, style, iframe, embed, object, meta, base, link
    List<String> f = new ArrayList<>();
    String htmlMd = "<script>alert(1)</script>\n\n"
        + "Hello <script>alert(2)</script>world\n\n"
        + "<iframe src=\"https://evil.example\">fallback</iframe>\n\n"
        + "<embed src=\"x.swf\" />\n\n"
        + "<object data=\"x.swf\">fallback</object>\n\n"
        + "<style>body{display:none}</style>\n\n"
        + "<meta http-equiv=\"refresh\" content=\"0;url=evil\" />\n\n"
        + "<base href=\"https://evil.example/\" />\n\n"
        + "<link rel=\"stylesheet\" href=\"https://evil.example/x.css\" />\n\n"
        + "<form action=\"javascript:alert(1)\"><p>kept text</p></form>\n";
    String out = Kramdown.convert(htmlMd, null, MarkdownSafety.STRIP_WARN, null, f);
    check(!out.contains("<script") && !out.contains("alert(1)") && !out.contains("alert(2)")
        && !out.contains("<iframe") && !out.contains("<embed") && !out.contains("<object")
        && !out.contains("<style") && !out.contains("<meta") && !out.contains("<base")
        && !out.contains("<link") && !out.contains("<form"), "dangerous tags dropped: " + out);
    check(out.contains("Hello world") && out.contains("<p>kept text</p>"), "safe surrounding/inner text kept: " + out);
    check(f.size() >= 10, "findings reported: " + f);

    // Event handlers, srcdoc, formaction, srcset on raw HTML
    f.clear();
    String attrsMd = "<div OnClick=\"alert(1)\" class=\"box\">ok</div>\n\n"
        + "<img src=\"ok.png\" onerror=\"alert(1)\" srcset=\"javascript:alert(2) 1x\" />\n\n"
        + "<button formaction=\"javascript:alert(3)\">btn</button>\n";
    String attrsOut = Kramdown.convert(attrsMd, null, MarkdownSafety.STRIP_WARN, null, f);
    check(attrsOut.contains("<div class=\"box\">ok</div>") && !attrsOut.contains("onclick") && !attrsOut.contains("OnClick")
        && !attrsOut.contains("onerror") && !attrsOut.contains("srcset") && !attrsOut.contains("formaction")
        && f.size() == 4, "raw HTML attrs stripped: " + attrsOut + " f=" + f);

    // Active SVG stripped, benign SVG geometry preserved
    f.clear();
    String svgMd = "<svg onload=\"alert(1)\" width=\"10\"><script>alert(2)</script>"
        + "<foreignObject><b>hi</b></foreignObject><animate onbegin=\"alert(3)\" />"
        + "<a xlink:href=\"javascript:alert(4)\"><rect width=\"10\" height=\"10\" /></a></svg>\n";
    String svgOut = Kramdown.convert(svgMd, null, MarkdownSafety.STRIP_WARN, null, f);
    check(svgOut.contains("<svg width=\"10\">") && svgOut.contains("<rect width=\"10\" height=\"10\" />")
        && !svgOut.contains("onload") && !svgOut.contains("<script") && !svgOut.contains("foreignObject")
        && !svgOut.contains("animate") && !svgOut.contains("javascript:"), "svg sanitized: " + svgOut);

    // CSS injection in style (including CSS escapes & comments), benign style preserved
    String[] badStyles = {
        "<p style=\"background:url(javascript:alert(1))\">x</p>",
        "<p style=\"width:expression(alert(1))\">x</p>",
        "<p style=\"background:url(\\6a avascript:alert(1))\">x</p>",
        "<p style=\"background:/*c*/url(javascript:alert(1))\">x</p>",
        "<p style=\"@import url(evil.css)\">x</p>",
        "Text\n{: style=\"behavior:url(x.htc)\"}"
    };
    for (String md : badStyles) {
      f.clear();
      String sOut = Kramdown.convert(md, null, MarkdownSafety.STRIP_WARN, null, f);
      check(!sOut.contains("style=") && f.size() == 1, "dangerous CSS stripped: " + md + " -> " + sOut);
    }
    f.clear();
    String goodStyle = Kramdown.convert("Text\n{: style=\"color: #333; width: 50%\"}", null, MarkdownSafety.STRIP_WARN, null, f);
    check(goodStyle.equals("<p style=\"color: #333; width: 50%\">Text</p>\n") && f.isEmpty(), "benign style kept: " + goodStyle);
  }

  private static void testKramdownEscapeHatches() {
    // {::nomarkdown}
    List<String> f = new ArrayList<>();
    String nmOut = Kramdown.convert("Before\n\n{::nomarkdown}<script>alert(1)</script>{:/}\n\nAfter\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(!nmOut.contains("<script") && nmOut.contains("Before") && nmOut.contains("After") && f.size() == 1,
        "nomarkdown stripped: " + nmOut + " f=" + f);

    // {::options} trying to inject via footnote_link_text / math_engine
    f.clear();
    String optOut = Kramdown.convert(
        "{::options footnote_link_text=\"%s<script>alert(1)</script>\" /}\n\nRef[^1].\n\n[^1]: note\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(!optOut.contains("<script") && f.size() == 1, "inline options stripped: " + optOut + " f=" + f);

    // Even if footnote_link_text / footnote_prefix come from config, converter escapes them in strip mode
    f.clear();
    String cfgFnOut = Kramdown.convert("Ref[^1].\n\n[^1]: note\n",
        Map.of("footnote_link_text", "%s<script>x</script>", "footnote_prefix", "\" onclick=\"alert(1)\" x=\""),
        MarkdownSafety.STRIP_WARN, null, f);
    check(!cfgFnOut.contains("<script>") && !cfgFnOut.contains("onclick=\"alert"), "config footnote opts escaped: " + cfgFnOut);
    check(f.size() == 2, "config footnote opts warned: " + f);

    // Standalone image <figcaption> unescaped alt quirk
    f.clear();
    String figOut = Kramdown.convert("![<img src=x onerror=alert(1)>](ok.png){:standalone}\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(figOut.contains("<figcaption>&lt;img src=x onerror=alert(1)&gt;</figcaption>") && f.size() == 1,
        "standalone figcaption escaped: " + figOut + " f=" + f);

    // Span math with IAL unescaped quirk
    f.clear();
    String mathOut = Kramdown.convert("x $$<script>alert(1)</script>$${:.m}\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(!mathOut.contains("<script>") && mathOut.contains("&lt;script&gt;") && f.size() == 1,
        "span math with IAL escaped: " + mathOut + " f=" + f);

    // {::comment} breakout
    f.clear();
    String cmtOut = Kramdown.convert("{::comment}--><script>alert(1)</script><!--{:/}\n\nSafe\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(!cmtOut.contains("<script") && cmtOut.contains("Safe") && f.size() == 1,
        "comment breakout stripped: " + cmtOut + " f=" + f);

    // XML PI and IE conditional comment
    f.clear();
    String piOut = Kramdown.convert("<div><?xml-stylesheet href=\"x\"?><!--[if IE]><script>alert(1)</script><![endif]-->ok</div>\n",
        null, MarkdownSafety.STRIP_WARN, null, f);
    check(!piOut.contains("<?") && !piOut.contains("<script") && piOut.contains("ok") && f.size() == 2,
        "PI and conditional comment stripped: " + piOut + " f=" + f);
  }

  private static void testCustomPolicies() {
    // Allow iframe & embed explicitly, while still stripping on* and javascript: src on them
    MarkdownSafety withIframe = MarkdownSafety.STRIP_WARN.toBuilder().allowElements("iframe", "embed").build();
    List<String> f = new ArrayList<>();
    String okIframe = Kramdown.convert("<iframe src=\"https://example.org/embed\" width=\"400\"></iframe>\n\n<embed src=\"https://example.org/a.pdf\" />\n",
        null, withIframe, null, f);
    check(okIframe.contains("<iframe src=\"https://example.org/embed\" width=\"400\"></iframe>")
        && okIframe.contains("<embed src=\"https://example.org/a.pdf\" />") && f.isEmpty(),
        "allowed iframe/embed preserved: " + okIframe + " f=" + f);

    f.clear();
    String badIframe = Kramdown.convert("<iframe src=\"javascript:alert(1)\" onload=\"alert(2)\"></iframe>\n",
        null, withIframe, null, f);
    check(badIframe.contains("<iframe></iframe>") && !badIframe.contains("javascript:") && !badIframe.contains("onload")
        && f.size() == 2, "allowed iframe still strips js/onload: " + badIframe + " f=" + f);

    // Extra blockElements("svg")
    MarkdownSafety noSvg = MarkdownSafety.STRIP_WARN.toBuilder().blockElements("svg").build();
    f.clear();
    String svgOut = Kramdown.convert("<svg><rect width=\"10\" /></svg>\n", null, noSvg, null, f);
    check(!svgOut.contains("<svg") && f.size() == 1, "blockElements(svg): " + svgOut);

    // Strict allowlist mode (STRICT_HTML_ELEMENTS / FHIR_XHTML_ELEMENTS)
    MarkdownSafety strict = MarkdownSafety.builder(MarkdownSafety.Mode.STRIP_WARN)
        .allowedElements(MarkdownSafety.STRICT_HTML_ELEMENTS).build();
    f.clear();
    String strictOut = Kramdown.convert("<details><summary>More</summary><p>ok</p></details>\n\n<marquee>scroll</marquee>\n",
        null, strict, null, f);
    check(strictOut.contains("<details>") && !strictOut.contains("<marquee") && strictOut.contains("scroll")
        && f.size() == 1, "strict allowlist: " + strictOut + " f=" + f);

    MarkdownSafety xhtml = MarkdownSafety.builder(MarkdownSafety.Mode.STRIP_WARN)
        .allowedElements(MarkdownSafety.FHIR_XHTML_ELEMENTS).build();
    f.clear();
    String xhtmlOut = Kramdown.convert("<details><p>ok</p></details>\n", null, xhtml, null, f);
    check(!xhtmlOut.contains("<details") && xhtmlOut.contains("<p>ok</p>") && f.size() == 1,
        "FHIR_XHTML_ELEMENTS allowlist: " + xhtmlOut);
  }

  private static void testBenignIgMarkdownZeroFalsePositives() {
    String md = "# Heading\n{: .no_toc #custom-id}\n\n"
        + "* TOC\n{:toc}\n\n"
        + "Paragraph with [FHIR](https://hl7.org/fhir), [mail](mailto:a@b.org), [rel](page.html#sec), "
        + "![img](img/diagram.png){: width=\"200\"}.\n\n"
        + "<div markdown=\"1\" class=\"stu-note\" style=\"border: 1px solid #ccc\">\n"
        + "**Bold** inside div.\n"
        + "</div>\n\n"
        + "| Col A | Col B |\n"
        + "|:------|------:|\n"
        + "| 1 | 2 |\n{: .grid}\n\n"
        + "- [x] done\n"
        + "- [ ] todo\n\n"
        + "```html\n<script>alert('in code fence is safe')</script>\n```\n\n"
        + "Inline `<img onerror=\"alert(1)\">` code.\n";
    List<String> f = new ArrayList<>();
    String safe = Kramdown.convert(md, null, MarkdownSafety.STRIP_WARN, null, f);
    String raw = Kramdown.convert(md, null, MarkdownSafety.OFF, null, null);
    check(f.isEmpty(), "benign IG markdown must have 0 findings: " + f);
    check(safe.equals(raw), "benign IG markdown output must be identical to OFF");
  }

  private static void testShimEndToEndAndCliResolution() throws Exception {
    Path root = Files.createTempDirectory("kramdown-safety-e2e");
    Path src = root.resolve("src");
    // _config.yml attempts to disable safety — must be ignored!
    write(src.resolve("_config.yml"), "kramdown:\n  markdown_safety: off\n");
    write(src.resolve("_data/artifacts.json"),
        "[{\"name\":\"MyProfile\",\"desc\":\"See [link](javascript:alert(1)) and [ok](https://hl7.org)\"}]");
    // Template .html page: its own <script> MUST be untouched, while markdownify output in JSON MUST be sanitized!
    write(src.resolve("artifacts.html"),
        "---\n---\n<script>const data = [\n"
        + "{% for a in site.data.artifacts %}{{ a.desc | markdownify | jsonify }}{% endfor %}\n"
        + "];</script>");
    // .md page with both DSL and raw HTML active content
    write(src.resolve("page.md"),
        "---\n---\nHello [bad](javascript:alert(1)) and <script>alert(2)</script>\n{: onclick=\"alert(3)\"}\n");

    // 1) Default Shim.Options (= STRIP_WARN)
    List<String> log = new ArrayList<>();
    Path out1 = root.resolve("out1");
    Shim.Result r1 = Shim.build(src, out1, new Shim.Options().log(log::add));
    String artHtml = read(out1.resolve("artifacts.html"));
    String pageHtml = read(out1.resolve("page.html"));
    check(artHtml.startsWith("<script>const data = [") && artHtml.contains("https://hl7.org")
        && !artHtml.contains("javascript:alert(1)"), "artifacts.html template script kept, markdownify JSON sanitized: " + artHtml);
    check(!pageHtml.contains("javascript:") && !pageHtml.contains("<script") && !pageHtml.contains("onclick")
        && pageHtml.contains("Hello <a>bad</a>"), "page.md sanitized: " + pageHtml);
    check(r1.securityWarnings.size() == 4, "4 security warnings expected, got " + r1.securityWarnings);
    check(log.stream().filter(l -> l.startsWith("  Kramdown Security Warning: ")).count() == 4,
        "4 security warning log lines expected: " + log);

    // 2) ERROR mode: fails build atomically without touching destination
    Path out2 = root.resolve("out2");
    write(out2.resolve("existing.html"), "untouched");
    try {
      Shim.build(src, out2, new Shim.Options().log(l -> {}).markdownSafety(MarkdownSafety.ERROR));
      check(false, "ERROR mode must fail the build");
    } catch (ShimException e) {
      check(e.isRenderFailure() && e.getMessage().contains("Unsafe markdown content"), "ERROR exception: " + e.getMessage());
    }
    check(read(out2.resolve("existing.html")).equals("untouched") && !Files.exists(out2.resolve("page.html")),
        "ERROR mode leaves destination untouched");

    // 3) OFF mode: exact Ruby parity, zero security warnings
    Path out3 = root.resolve("out3");
    Shim.Result r3 = Shim.build(src, out3, new Shim.Options().log(l -> {}).markdownSafety(MarkdownSafety.OFF));
    check(read(out3.resolve("artifacts.html")).contains("javascript:alert(1)") && r3.securityWarnings.isEmpty(),
        "OFF mode preserves raw output");

    // 4) Main.resolveMarkdownSafety CLI parsing
    MarkdownSafety resolved = Main.resolveMarkdownSafety("strip-warn", "iframe, embed", "svg");
    check(resolved.mode() == MarkdownSafety.Mode.STRIP_WARN
        && resolved.isElementAllowed("iframe") && resolved.isElementAllowed("embed")
        && !resolved.isElementAllowed("svg") && !resolved.isElementAllowed("script"),
        "CLI resolveMarkdownSafety: " + resolved);
    boolean badMode = false;
    try {
      Main.resolveMarkdownSafety("bogus", null, null);
    } catch (IllegalArgumentException e) {
      badMode = true;
    }
    check(badMode, "invalid mode rejected");
  }

  private static void check(boolean ok, String what) {
    checks++;
    if (!ok) {
      System.out.println("FAIL: " + what);
      System.exit(1);
    }
  }

  private static void write(Path p, String s) throws Exception {
    Files.createDirectories(p.getParent());
    Files.writeString(p, s, StandardCharsets.UTF_8);
  }

  private static String read(Path p) throws Exception {
    return Files.readString(p, StandardCharsets.UTF_8);
  }
}
