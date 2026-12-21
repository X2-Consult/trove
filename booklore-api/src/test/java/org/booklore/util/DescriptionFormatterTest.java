package org.booklore.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

// The same cases as description-format.spec.ts.
class DescriptionFormatterTest {

    @Test
    void rendersAnEntityEscapedDescriptionAsHtml() {
        String stored = "&lt;p&gt;Sophia doesn&rsquo;t bow &mdash; ever.&lt;/p&gt;\n&lt;p&gt;Elena is patient.&lt;/p&gt;";
        assertThat(DescriptionFormatter.toSimpleHtml(stored)).isEqualTo("<p>Sophia doesn’t bow — ever.</p>\n<p>Elena is patient.</p>");
    }

    @Test
    void unescapesDoubleEscapedDescriptions() {
        assertThat(DescriptionFormatter.toSimpleHtml("&amp;lt;p&amp;gt;Hello&amp;lt;/p&amp;gt;")).isEqualTo("<p>Hello</p>");
    }

    @Test
    void keepsSimpleFormatting() {
        String html = "<p>One <b>two</b> <i>three</i> <em>four</em> <strong>five</strong></p><ul><li>a</li></ul><br><blockquote>q</blockquote><h3>h</h3>";
        assertThat(DescriptionFormatter.toSimpleHtml(html)).isEqualTo(html);
    }

    @Test
    void dropsOtherTagsButKeepsTheirTextAndDropsEveryAttribute() {
        String html = "<p class=\"x\" style=\"color:red\" onclick=\"alert(1)\">Hi <font color=\"red\">there</font><img src=\"x\" onerror=\"alert(1)\"></p><table><tr><td>cell</td></tr></table>";
        assertThat(DescriptionFormatter.toSimpleHtml(html)).isEqualTo("<p>Hi there</p>cell");
    }

    @Test
    void removesScriptsAndStylesWithTheirContents() {
        assertThat(DescriptionFormatter.toSimpleHtml("<p>ok</p><script>alert(1)</script><style>p{}</style><iframe src=\"https://evil.example\"></iframe>"))
                .isEqualTo("<p>ok</p>");
    }

    @Test
    void turnsLinksIntoDefangedTextNeverAnchors() {
        String out = DescriptionFormatter.toSimpleHtml("<p>Read <a href=\"https://evil.example.com/path?a=b.c\">the sequel</a> now</p>");
        assertThat(out).doesNotContain("<a").doesNotContain("href");
        assertThat(out).isEqualTo("<p>Read the sequel (hxxps[:]//evil[.]example[.]com/path?a=b.c) now</p>");
    }

    @Test
    void doesNotRepeatTheTargetWhenTheLinkTextAlreadyShowsIt() {
        assertThat(DescriptionFormatter.toSimpleHtml("<a href=\"https://www.example.com/\">www.example.com</a>")).isEqualTo("www[.]example[.]com");
    }

    @Test
    void dropsJavascriptAndMailtoLinkTargets() {
        assertThat(DescriptionFormatter.toSimpleHtml("<a href=\"javascript:alert(1)\">click</a> <a href=\"mailto:a@b.c\">mail</a>")).isEqualTo("click mail");
    }

    @Test
    void defangsBareUrlsAndLeavesSentencePunctuationAlone() {
        assertThat(DescriptionFormatter.toSimpleHtml("<p>Visit https://author.example.com, or www.example.org.</p>"))
                .isEqualTo("<p>Visit hxxps[:]//author[.]example[.]com, or www[.]example[.]org.</p>");
    }

    @Test
    void keepsParagraphsAndLineBreaksOfPlainText() {
        assertThat(DescriptionFormatter.toSimpleHtml("First line\nsecond line\n\nNext paragraph"))
                .isEqualTo("<p>First line<br>second line</p><p>Next paragraph</p>");
    }

    @Test
    void decodesEntitiesInPlainText() {
        assertThat(DescriptionFormatter.toSimpleHtml("Isn&rsquo;t it &amp; more")).isEqualTo("<p>Isn’t it &amp; more</p>");
    }

    @Test
    void returnsNullForNothing() {
        assertThat(DescriptionFormatter.toSimpleHtml(null)).isNull();
        assertThat(DescriptionFormatter.toSimpleHtml("   ")).isNull();
        assertThat(DescriptionFormatter.toSimpleHtml("<script>x</script>")).isNull();
        assertThat(DescriptionFormatter.toPlainText(null)).isNull();
        assertThat(DescriptionFormatter.toPlainText("<p> </p>")).isNull();
    }

    @Test
    void plainTextKeepsParagraphsAndLines() {
        assertThat(DescriptionFormatter.toPlainText("&lt;p&gt;One &lt;b&gt;bold&lt;/b&gt;.&lt;/p&gt;&lt;p&gt;Two&lt;br&gt;lines.&lt;/p&gt;&lt;ul&gt;&lt;li&gt;a&lt;/li&gt;&lt;li&gt;b&lt;/li&gt;&lt;/ul&gt;"))
                .isEqualTo("One bold.\n\nTwo\nlines.\n\na\nb");
    }

    @Test
    void plainTextDefangsUrls() {
        assertThat(DescriptionFormatter.toPlainText("<a href=\"http://x.example\">site</a>")).isEqualTo("site (hxxp[:]//x[.]example)");
    }

    @Test
    void defangUrlDefangsTheSchemeAndTheHostDotsOnly() {
        assertThat(DescriptionFormatter.defangUrl("https://a.b.com/x.html")).isEqualTo("hxxps[:]//a[.]b[.]com/x.html");
        assertThat(DescriptionFormatter.defangUrl("HTTP://A.COM")).isEqualTo("hxxp[:]//A[.]COM");
        assertThat(DescriptionFormatter.defangUrl("ftp://f.example/x")).isEqualTo("fxp[:]//f[.]example/x");
        assertThat(DescriptionFormatter.defangUrl("www.example.com")).isEqualTo("www[.]example[.]com");
    }

    @Test
    void unescapeEscapedHtmlOnlyTouchesEscapedTags() {
        assertThat(DescriptionFormatter.unescapeEscapedHtml("&lt;p&gt;It&rsquo;s here.&lt;/p&gt;")).isEqualTo("<p>It’s here.</p>");
        assertThat(DescriptionFormatter.unescapeEscapedHtml("&amp;lt;p&amp;gt;Hi&amp;lt;/p&amp;gt;")).isEqualTo("<p>Hi</p>");
        assertThat(DescriptionFormatter.unescapeEscapedHtml("<p>Real &lt;b&gt; tag</p>")).isEqualTo("<p>Real &lt;b&gt; tag</p>");
        assertThat(DescriptionFormatter.unescapeEscapedHtml("Tom &amp; Jerry")).isEqualTo("Tom &amp; Jerry");
        assertThat(DescriptionFormatter.unescapeEscapedHtml(null)).isNull();
    }
}
