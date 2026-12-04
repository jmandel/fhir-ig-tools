package org.hl7.fhir.jekyll.kramdown;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Defense-in-depth active-content policy for Kramdown conversion (covering both Markdown/Kramdown
 * DSL constructs and raw HTML embedded in Markdown).
 *
 * <p>Immutable and thread-safe. Callers pick a {@link Mode} (default for site builds:
 * {@link #STRIP_WARN}) and may optionally customize element/URL/extension rules via
 * {@link #toBuilder()} or {@link #builder(Mode)} — for example, permitting {@code iframe}/{@code embed}
 * where a build explicitly wants them, or switching to a strict element allowlist.
 *
 * <p>Safety configuration is engine-enforced and must never be weakened by author-controlled
 * {@code _config.yml} or inline {@code {::options}} directives.
 */
public final class MarkdownSafety {

  /** Enforcement mode for detected active/unsafe content. */
  public enum Mode {
    /** Exact Ruby kramdown 2.6.1 parity: no scanning or modification. */
    OFF("off"),
    /** Report findings as warnings, leaving rendered HTML unchanged. */
    WARN("warn"),
    /** Strip/neutralize active content silently. */
    STRIP("strip"),
    /** Strip/neutralize active content and report each finding as a warning. */
    STRIP_WARN("strip-warn"),
    /** Fail conversion on the first finding (throws {@link KramdownError}). */
    ERROR("error");

    private final String cliName;

    Mode(String cliName) {
      this.cliName = cliName;
    }

    public String cliName() {
      return cliName;
    }

    public boolean isEnabled() {
      return this != OFF;
    }

    public boolean strips() {
      return this == STRIP || this == STRIP_WARN;
    }

    public boolean warns() {
      return this == WARN || this == STRIP_WARN;
    }

    public boolean isError() {
      return this == ERROR;
    }

    /** Parses a CLI/env value ({@code off}, {@code warn}, {@code strip}, {@code strip-warn}, {@code error}). */
    public static Mode parse(String raw) {
      if (raw == null) {
        throw new IllegalArgumentException("markdown safety mode must not be null");
      }
      String norm = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
      switch (norm) {
        case "off":
          return OFF;
        case "warn":
          return WARN;
        case "strip":
          return STRIP;
        case "strip-warn":
        case "sanitize":
          return STRIP_WARN;
        case "error":
        case "fail":
          return ERROR;
        default:
          throw new IllegalArgumentException(
              "Unknown markdown safety mode '" + raw + "' (expected: off, warn, strip, strip-warn, error)");
      }
    }
  }

  /**
   * Default blocked HTML/SVG/MathML elements: active execution, embedding, metadata/navigation
   * hijacking, styling, and forms. Benign inline SVG geometry ({@code svg}, {@code g}, {@code path},
   * etc.) remains permitted unless explicitly blocked, while active SVG elements ({@code foreignobject},
   * {@code animate*}, {@code set}, {@code handler}, {@code listener}) are blocked.
   */
  public static final Set<String> DEFAULT_BLOCKED_ELEMENTS = unmodifiableLowerSet(Set.of(
      "script", "iframe", "frame", "frameset", "object", "embed", "applet",
      "base", "meta", "link", "form", "style", "noscript", "template",
      "portal", "fencedframe",
      // Active SVG / MathML elements
      "foreignobject", "animate", "animatetransform", "animatemotion", "set", "handler", "listener", "maction"
  ));

  /**
   * Elements whose entire subtree is dropped (rather than unwrapped) when stripped, because their
   * children are executable code, raw CSS, foreign content, or fallback markup.
   */
  static final Set<String> OPAQUE_DROP_ELEMENTS = unmodifiableLowerSet(Set.of(
      "script", "style", "iframe", "frame", "frameset", "object", "embed", "applet",
      "base", "meta", "link", "noscript", "template", "portal", "fencedframe",
      "foreignobject", "animate", "animatetransform", "animatemotion", "set", "handler", "listener", "maction",
      "textarea", "title", "xmp"
  ));

  /**
   * FHIR Narrative XHTML allowed elements (mirroring {@code org.hl7.fhir.validation.instance.type.XhtmlValidator}).
   * May be passed to {@link Builder#allowedElements(Collection)} for strict allowlist mode.
   */
  public static final Set<String> FHIR_XHTML_ELEMENTS = unmodifiableLowerSet(Set.of(
      "p", "br", "div", "h1", "h2", "h3", "h4", "h5", "h6", "a", "span", "b", "em", "i", "strong",
      "small", "big", "tt", "dfn", "q", "var", "abbr", "acronym", "cite", "blockquote", "hr",
      "address", "bdo", "kbd", "sub", "sup", "ul", "ol", "li", "dl", "dt", "dd", "pre",
      "table", "caption", "colgroup", "col", "thead", "tr", "tfoot", "tbody", "th", "td",
      "code", "samp", "img", "map", "area"
  ));

  /**
   * Strict allowlist extending {@link #FHIR_XHTML_ELEMENTS} with benign HTML5 elements commonly
   * used in Markdown/GFM IG pages (e.g. {@code del}, {@code details}, {@code figure}, {@code mark}).
   */
  public static final Set<String> STRICT_HTML_ELEMENTS;

  static {
    Set<String> s = new LinkedHashSet<>(FHIR_XHTML_ELEMENTS);
    s.addAll(Set.of(
        "del", "ins", "s", "u", "mark", "figure", "figcaption", "details", "summary",
        "section", "article", "aside", "header", "footer", "nav", "main", "time", "wbr", "input"
    ));
    STRICT_HTML_ELEMENTS = Collections.unmodifiableSet(s);
  }

  /** Default allowlisted URL schemes (relative URLs and {@code #fragments} are always allowed). */
  public static final Set<String> DEFAULT_ALLOWED_URL_SCHEMES = unmodifiableLowerSet(Set.of(
      "http", "https", "mailto", "ftp", "ftps", "tel"
  ));

  /** Attributes whose values are parsed as URLs (scheme checked). */
  static final Set<String> URL_ATTRIBUTES = unmodifiableLowerSet(Set.of(
      "href", "src", "xlink:href", "action", "formaction", "poster", "cite",
      "data", "codebase", "background", "longdesc", "ping", "dynsrc", "lowsrc"
  ));

  /** Non-{@code on*} attributes that are always unsafe regardless of value. */
  static final Set<String> DANGEROUS_ATTRIBUTES = unmodifiableLowerSet(Set.of(
      "srcdoc", "formaction", "xlink:actuate"
  ));

  public static final MarkdownSafety OFF = builder(Mode.OFF).build();
  public static final MarkdownSafety WARN = builder(Mode.WARN).build();
  public static final MarkdownSafety STRIP = builder(Mode.STRIP).build();
  public static final MarkdownSafety STRIP_WARN = builder(Mode.STRIP_WARN).build();
  public static final MarkdownSafety ERROR = builder(Mode.ERROR).build();

  private final Mode mode;
  private final Set<String> blockedElements;
  private final Set<String> allowedElements; // null = blocklist mode; non-null = strict allowlist mode
  private final Set<String> allowedUrlSchemes;
  private final boolean allowSafeDataImages;
  private final boolean allowNomarkdown;
  private final boolean allowInlineOptions;
  private final boolean allowDangerousStyles;

  private MarkdownSafety(Builder b) {
    this.mode = Objects.requireNonNull(b.mode, "mode");
    this.blockedElements = Collections.unmodifiableSet(new LinkedHashSet<>(b.blockedElements));
    this.allowedElements = b.allowedElements == null ? null
        : Collections.unmodifiableSet(new LinkedHashSet<>(b.allowedElements));
    this.allowedUrlSchemes = Collections.unmodifiableSet(new LinkedHashSet<>(b.allowedUrlSchemes));
    this.allowSafeDataImages = b.allowSafeDataImages;
    this.allowNomarkdown = b.allowNomarkdown;
    this.allowInlineOptions = b.allowInlineOptions;
    this.allowDangerousStyles = b.allowDangerousStyles;
  }

  public static MarkdownSafety of(Mode mode) {
    Objects.requireNonNull(mode, "mode");
    switch (mode) {
      case OFF: return OFF;
      case WARN: return WARN;
      case STRIP: return STRIP;
      case STRIP_WARN: return STRIP_WARN;
      case ERROR: return ERROR;
      default: throw new IllegalStateException("Unexpected mode: " + mode);
    }
  }

  public static Builder builder(Mode mode) {
    return new Builder(mode);
  }

  public Builder toBuilder() {
    Builder b = new Builder(mode);
    b.blockedElements = new LinkedHashSet<>(blockedElements);
    b.allowedElements = allowedElements == null ? null : new LinkedHashSet<>(allowedElements);
    b.allowedUrlSchemes = new LinkedHashSet<>(allowedUrlSchemes);
    b.allowSafeDataImages = allowSafeDataImages;
    b.allowNomarkdown = allowNomarkdown;
    b.allowInlineOptions = allowInlineOptions;
    b.allowDangerousStyles = allowDangerousStyles;
    return b;
  }

  public Mode mode() {
    return mode;
  }

  public boolean isEnabled() {
    return mode.isEnabled();
  }

  public Set<String> blockedElements() {
    return blockedElements;
  }

  /** Strict element allowlist, or {@code null} when running in blocklist mode (the default). */
  public Set<String> allowedElements() {
    return allowedElements;
  }

  public Set<String> allowedUrlSchemes() {
    return allowedUrlSchemes;
  }

  public boolean allowSafeDataImages() {
    return allowSafeDataImages;
  }

  public boolean allowNomarkdown() {
    return allowNomarkdown;
  }

  public boolean allowInlineOptions() {
    return allowInlineOptions;
  }

  public boolean allowDangerousStyles() {
    return allowDangerousStyles;
  }

  /** Returns whether a raw HTML element (lowercased tag name) is permitted under this policy. */
  public boolean isElementAllowed(String lowerTagName) {
    if (blockedElements.contains(lowerTagName)) {
      return false;
    }
    if (allowedElements != null) {
      return allowedElements.contains(lowerTagName);
    }
    return true;
  }

  static boolean dropsSubtreeOnStrip(String lowerTagName) {
    return OPAQUE_DROP_ELEMENTS.contains(lowerTagName);
  }

  public static final class Builder {
    private Mode mode;
    private Set<String> blockedElements = new LinkedHashSet<>(DEFAULT_BLOCKED_ELEMENTS);
    private Set<String> allowedElements; // null = blocklist mode
    private Set<String> allowedUrlSchemes = new LinkedHashSet<>(DEFAULT_ALLOWED_URL_SCHEMES);
    private boolean allowSafeDataImages = true;
    private boolean allowNomarkdown = false;
    private boolean allowInlineOptions = false;
    private boolean allowDangerousStyles = false;

    private Builder(Mode mode) {
      this.mode = Objects.requireNonNull(mode, "mode");
    }

    public Builder mode(Mode mode) {
      this.mode = Objects.requireNonNull(mode, "mode");
      return this;
    }

    /** Permits the named HTML elements (removes from blocklist; adds to allowlist if active). */
    public Builder allowElements(String... elements) {
      for (String e : elements) {
        addAllowedElement(e);
      }
      return this;
    }

    /** Permits the named HTML elements (removes from blocklist; adds to allowlist if active). */
    public Builder allowElements(Collection<String> elements) {
      for (String e : elements) {
        addAllowedElement(e);
      }
      return this;
    }

    private void addAllowedElement(String e) {
      String n = normalizeName(e);
      if (!n.isEmpty()) {
        blockedElements.remove(n);
        if (allowedElements != null) {
          allowedElements.add(n);
        }
      }
    }

    /** Blocks the named HTML elements (adds to blocklist; removes from allowlist if active). */
    public Builder blockElements(String... elements) {
      for (String e : elements) {
        addBlockedElement(e);
      }
      return this;
    }

    /** Blocks the named HTML elements (adds to blocklist; removes from allowlist if active). */
    public Builder blockElements(Collection<String> elements) {
      for (String e : elements) {
        addBlockedElement(e);
      }
      return this;
    }

    private void addBlockedElement(String e) {
      String n = normalizeName(e);
      if (!n.isEmpty()) {
        blockedElements.add(n);
        if (allowedElements != null) {
          allowedElements.remove(n);
        }
      }
    }

    /**
     * Switches to strict element allowlist mode (pass {@code null} to return to blocklist mode).
     * Elements in the allowlist are also removed from the blocklist.
     */
    public Builder allowedElements(Collection<String> elements) {
      if (elements == null) {
        this.allowedElements = null;
      } else {
        this.allowedElements = new LinkedHashSet<>();
        for (String e : elements) {
          String n = normalizeName(e);
          if (!n.isEmpty()) {
            this.allowedElements.add(n);
            this.blockedElements.remove(n);
          }
        }
      }
      return this;
    }

    public Builder allowedUrlSchemes(Collection<String> schemes) {
      this.allowedUrlSchemes = new LinkedHashSet<>();
      for (String s : schemes) {
        String n = normalizeName(s);
        if (n.endsWith(":")) {
          n = n.substring(0, n.length() - 1);
        }
        if (!n.isEmpty()) {
          this.allowedUrlSchemes.add(n);
        }
      }
      return this;
    }

    public Builder allowUrlSchemes(String... schemes) {
      for (String s : schemes) {
        String n = normalizeName(s);
        if (n.endsWith(":")) {
          n = n.substring(0, n.length() - 1);
        }
        if (!n.isEmpty()) {
          this.allowedUrlSchemes.add(n);
        }
      }
      return this;
    }

    /** Whether base64 raster {@code data:image/(png|jpeg|jpg|gif|webp)} URLs are permitted on {@code img[src]}. */
    public Builder allowSafeDataImages(boolean allow) {
      this.allowSafeDataImages = allow;
      return this;
    }

    /** Whether Kramdown {@code {::nomarkdown}} raw HTML blocks/spans are permitted. */
    public Builder allowNomarkdown(boolean allow) {
      this.allowNomarkdown = allow;
      return this;
    }

    /** Whether Kramdown {@code {::options ...}} inline directives are permitted. */
    public Builder allowInlineOptions(boolean allow) {
      this.allowInlineOptions = allow;
      return this;
    }

    /** Whether CSS active constructs ({@code expression()}, {@code url(javascript:...)}, {@code @import}) in {@code style} are permitted. */
    public Builder allowDangerousStyles(boolean allow) {
      this.allowDangerousStyles = allow;
      return this;
    }

    public MarkdownSafety build() {
      return new MarkdownSafety(this);
    }
  }

  private static String normalizeName(String s) {
    return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
  }

  private static Set<String> unmodifiableLowerSet(Set<String> in) {
    Set<String> out = new LinkedHashSet<>();
    for (String s : in) {
      out.add(s.toLowerCase(Locale.ROOT));
    }
    return Collections.unmodifiableSet(out);
  }

  @Override
  public String toString() {
    return "MarkdownSafety{mode=" + mode.cliName()
        + (allowedElements != null ? ", allowlist=" + allowedElements.size() : ", blocklist=" + blockedElements.size())
        + "}";
  }
}
