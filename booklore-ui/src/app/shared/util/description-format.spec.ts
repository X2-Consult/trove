import {describe, expect, it} from 'vitest';
import {defangUrl, descriptionToPlainText, formatDescription} from './description-format';

describe('formatDescription', () => {
  it('renders an entity-escaped description as HTML instead of showing the tags', () => {
    const stored = '&lt;p&gt;Rowan and Piper share an apartment.&lt;/p&gt; &lt;p&gt;Rowan is the one who dates.&lt;/p&gt;';
    expect(formatDescription(stored)).toBe('<p>Rowan and Piper share an apartment.</p> <p>Rowan is the one who dates.</p>');
  });

  it('unescapes double-escaped descriptions', () => {
    expect(formatDescription('&amp;lt;p&amp;gt;Hello&amp;lt;/p&amp;gt;')).toBe('<p>Hello</p>');
  });

  it('keeps simple formatting', () => {
    const html = '<p>One <b>two</b> <i>three</i> <em>four</em> <strong>five</strong></p><ul><li>a</li></ul><br><blockquote>q</blockquote><h3>h</h3>';
    expect(formatDescription(html)).toBe(html);
  });

  it('drops other tags but keeps their text, and drops every attribute', () => {
    const html = '<p class="x" style="color:red" onclick="alert(1)">Hi <font color="red">there</font><img src="x" onerror="alert(1)"></p><table><tr><td>cell</td></tr></table>';
    expect(formatDescription(html)).toBe('<p>Hi there</p>cell');
  });

  it('removes scripts and styles with their contents', () => {
    expect(formatDescription('<p>ok</p><script>alert(1)</script><style>p{}</style><iframe src="https://evil.example"></iframe>')).toBe('<p>ok</p>');
  });

  it('turns links into defanged text, never anchors', () => {
    const out = formatDescription('<p>Read <a href="https://evil.example.com/path?a=b.c">the sequel</a> now</p>');
    expect(out).not.toContain('<a');
    expect(out).not.toContain('href');
    expect(out).toBe('<p>Read the sequel (hxxps[:]//evil[.]example[.]com/path?a=b.c) now</p>');
  });

  it('does not repeat the target when the link text already shows it', () => {
    expect(formatDescription('<a href="https://www.example.com/">www.example.com</a>')).toBe('www[.]example[.]com');
  });

  it('drops javascript: and mailto: link targets', () => {
    expect(formatDescription('<a href="javascript:alert(1)">click</a> <a href="mailto:a@b.c">mail</a>')).toBe('click mail');
  });

  it('defangs bare URLs in text and leaves sentence punctuation alone', () => {
    expect(formatDescription('<p>Visit https://author.example.com, or www.example.org.</p>'))
      .toBe('<p>Visit hxxps[:]//author[.]example[.]com, or www[.]example[.]org.</p>');
  });

  it('keeps paragraphs and line breaks of a plain-text description', () => {
    expect(formatDescription('First line\nsecond line\n\nNext paragraph')).toBe('<p>First line<br>second line</p><p>Next paragraph</p>');
  });

  it('decodes entities in plain text', () => {
    expect(formatDescription('Isn&rsquo;t it &amp; more')).toBe('<p>Isn’t it &amp; more</p>');
  });

  it('returns an empty string for nothing', () => {
    expect(formatDescription(null)).toBe('');
    expect(formatDescription(undefined)).toBe('');
    expect(formatDescription('   ')).toBe('');
  });
});

describe('descriptionToPlainText', () => {
  it('flattens an escaped description to text with paragraph breaks', () => {
    expect(descriptionToPlainText('&lt;p&gt;One.&lt;/p&gt;&lt;p&gt;Two.&lt;/p&gt;')).toBe('One.\nTwo.');
  });

  it('defangs URLs', () => {
    expect(descriptionToPlainText('<a href="http://x.example">site</a>')).toBe('site (hxxp[:]//x[.]example)');
  });
});

describe('defangUrl', () => {
  it('defangs the scheme and the host dots only', () => {
    expect(defangUrl('https://a.b.com/x.html')).toBe('hxxps[:]//a[.]b[.]com/x.html');
    expect(defangUrl('HTTP://A.COM')).toBe('hxxp[:]//A[.]COM');
    expect(defangUrl('ftp://f.example/x')).toBe('fxp[:]//f[.]example/x');
    expect(defangUrl('www.example.com')).toBe('www[.]example[.]com');
  });
});
