package org.booklore.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Book descriptions come from files and metadata providers, so they are untrusted HTML. When
 * they leave Trove (OPDS, Kobo) they carry simple formatting only: paragraphs, line breaks,
 * emphasis, lists, quotes and headings. Every other tag is dropped (its text is kept), every
 * attribute is dropped, and links are never followable: an {@code <a>} becomes its text, its
 * target is shown after it, and every URL is defanged ({@code hxxps[:]//example[.]com}).
 * <p>
 * The web UI does the same in {@code description-format.ts}; keep the two in step.
 */
public final class DescriptionFormatter {

    private static final String[] SIMPLE_TAGS = {
            "p", "br", "hr", "div", "span",
            "b", "strong", "i", "em", "u", "s", "strike", "del", "sub", "sup", "small",
            "ul", "ol", "li", "blockquote",
            "h1", "h2", "h3", "h4", "h5", "h6",
    };
    private static final Safelist SIMPLE_FORMATTING = new Safelist().addTags(SIMPLE_TAGS);

    // Flattened to plain text, these start a new paragraph; br and li start a new line.
    private static final Set<String> PARAGRAPH_TAGS = Set.of("p", "div", "hr", "blockquote", "ul", "ol", "h1", "h2", "h3", "h4", "h5", "h6");
    private static final Set<String> LINE_TAGS = Set.of("br", "li");

    private static final Pattern REAL_TAG = Pattern.compile("</?[a-z][a-z0-9]*(\\s[^<>]*)?/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ESCAPED_TAG = Pattern.compile("&(?:amp;)?lt;/?[a-z][a-z0-9]*(\\s[^<>]*?)?/?&(?:amp;)?gt;", Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_IN_TEXT = Pattern.compile("\\b(?:(?:https?|ftp)://|www\\.)[^\\s<>\"'`]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_HREF = Pattern.compile("^(?:(?:https?|ftp)://|www\\.)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_PUNCTUATION = Pattern.compile("[.,;:!?'\")\\]}]+$");
    private static final Pattern SCHEME = Pattern.compile("^([a-z]+)://", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLANK_LINE = Pattern.compile("\\r?\\n\\s*\\r?\\n");
    private static final Pattern NEWLINE = Pattern.compile("\\r?\\n");

    private DescriptionFormatter() {
    }

    /** The description as safe HTML with simple formatting only and no followable links; null when empty. */
    public static String toSimpleHtml(String description) {
        Document doc = sanitize(description);
        if (doc == null) return null;
        String html = doc.body().html().trim();
        return html.isEmpty() ? null : html;
    }

    /** The description as plain text with paragraph breaks and defanged URLs; null when empty. */
    public static String toPlainText(String description) {
        Document doc = sanitize(description);
        if (doc == null) return null;
        StringBuilder text = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode textNode) {
                    text.append(textNode.getWholeText());
                } else if (node instanceof Element element) {
                    breakBefore(text, element.normalName());
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element element && PARAGRAPH_TAGS.contains(element.normalName())) {
                    text.append("\n\n");
                }
            }
        }, doc.body());
        String plain = text.toString()
                .replace('\u00a0', ' ')
                .replaceAll("[ \\t]+", " ")
                .replaceAll(" *\\n *", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        return plain.isEmpty() ? null : plain;
    }

    private static void breakBefore(StringBuilder text, String tag) {
        if (PARAGRAPH_TAGS.contains(tag)) text.append("\n\n");
        else if (LINE_TAGS.contains(tag)) text.append('\n');
    }

    public static String defangUrl(String url) {
        Matcher scheme = SCHEME.matcher(url);
        String prefix = "";
        String rest = url;
        if (scheme.find()) {
            prefix = scheme.group(1).toLowerCase(Locale.ROOT).replaceFirst("^http", "hxxp").replaceFirst("^ftp$", "fxp") + "[:]//";
            rest = url.substring(scheme.end());
        }
        int hostEnd = indexOfAny(rest, "/?#");
        String host = hostEnd == -1 ? rest : rest.substring(0, hostEnd);
        String path = hostEnd == -1 ? "" : rest.substring(hostEnd);
        return prefix + host.replace(".", "[.]") + path;
    }

    private static Document sanitize(String description) {
        if (description == null || description.isBlank()) return null;
        String unescaped = unescapeEscapedHtml(description);
        String html = REAL_TAG.matcher(unescaped).find() ? unescaped : plainTextToHtml(unescaped);

        Document dirty = Jsoup.parseBodyFragment(html);
        unwrapLinks(dirty);
        Document clean = new Cleaner(SIMPLE_FORMATTING).clean(dirty);
        defangTextNodes(clean.body());
        clean.outputSettings()
                .prettyPrint(false)
                .escapeMode(Entities.EscapeMode.xhtml)
                .charset("UTF-8");
        return clean;
    }

    /**
     * Some sources give the description entity-escaped ({@code &lt;p&gt;...}), which shows the
     * tags as text. Returns it unescaped when it holds escaped tags but no real ones (twice at
     * most, for double-escaped text), and otherwise unchanged. Applied whenever a description is
     * saved, see {@code BookMetadataEntity}.
     */
    public static String unescapeEscapedHtml(String text) {
        if (text == null) return null;
        String result = text;
        for (int i = 0; i < 2 && !REAL_TAG.matcher(result).find() && ESCAPED_TAG.matcher(result).find(); i++) {
            result = Parser.unescapeEntities(result, false);
        }
        return result;
    }

    /** Plain text keeps its paragraphs and line breaks. */
    private static String plainTextToHtml(String text) {
        StringBuilder html = new StringBuilder();
        for (String paragraph : BLANK_LINE.split(text.trim())) {
            html.append("<p>").append(NEWLINE.matcher(paragraph).replaceAll("<br>")).append("</p>");
        }
        return html.toString();
    }

    /** Replaces each link with its contents, followed by its target when the text doesn't already show it. */
    private static void unwrapLinks(Document doc) {
        for (Element link : doc.select("a")) {
            String href = link.attr("href").trim();
            if (LINK_HREF.matcher(href).find() && !comparableUrl(link.text()).contains(comparableUrl(href))) {
                link.after(new TextNode(" (" + href + ")"));
            }
            link.unwrap();
        }
    }

    private static void defangTextNodes(Element root) {
        List<TextNode> textNodes = new ArrayList<>();
        NodeTraversor.traverse((node, depth) -> {
            if (node instanceof TextNode textNode) textNodes.add(textNode);
        }, root);
        for (TextNode node : textNodes) {
            String text = node.getWholeText();
            String defanged = defangText(text);
            if (!defanged.equals(text)) node.text(defanged);
        }
    }

    private static String defangText(String text) {
        Matcher matcher = URL_IN_TEXT.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String match = matcher.group();
            Matcher trailing = TRAILING_PUNCTUATION.matcher(match);
            String punctuation = trailing.find() ? trailing.group() : "";
            String url = match.substring(0, match.length() - punctuation.length());
            matcher.appendReplacement(out, Matcher.quoteReplacement(defangUrl(url) + punctuation));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String comparableUrl(String url) {
        return url.trim().toLowerCase(Locale.ROOT)
                .replaceFirst("^(?:(?:https?|ftp)://)?(?:www\\.)?", "")
                .replaceFirst("/+$", "");
    }

    private static int indexOfAny(String text, String chars) {
        for (int i = 0; i < text.length(); i++) {
            if (chars.indexOf(text.charAt(i)) >= 0) return i;
        }
        return -1;
    }
}
