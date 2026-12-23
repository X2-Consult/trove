import DOMPurify from 'dompurify';

/**
 * Book descriptions come from files and metadata providers, so they are untrusted HTML.
 * They are shown with simple formatting only: paragraphs, line breaks, emphasis, lists,
 * quotes and headings. Every other tag is dropped (its text is kept), every attribute is
 * dropped, and links are never followable: an <a> becomes its text, its target is shown
 * after it, and every URL is defanged (hxxps[:]//example[.]com) so nothing turns it back
 * into a link.
 */

const SIMPLE_TAGS = [
  'p', 'br', 'hr', 'div', 'span',
  'b', 'strong', 'i', 'em', 'u', 's', 'strike', 'del', 'sub', 'sup', 'small',
  'ul', 'ol', 'li', 'blockquote',
  'h1', 'h2', 'h3', 'h4', 'h5', 'h6',
];

// Elements that start a new line when a description is flattened to plain text.
const BLOCK_TAGS = new Set(['p', 'div', 'br', 'hr', 'li', 'blockquote', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'ul', 'ol']);

const REAL_TAG = /<\/?[a-z][a-z0-9]*(\s[^<>]*)?\/?>/i;
const ESCAPED_TAG = /&(?:amp;)?lt;\/?[a-z][a-z0-9]*(\s[^<>]*?)?\/?&(?:amp;)?gt;/i;
const URL_IN_TEXT = /\b(?:(?:https?|ftp):\/\/|www\.)[^\s<>"'`]+/gi;
const LINK_HREF = /^(?:(?:https?|ftp):\/\/|www\.)/i;
const TRAILING_PUNCTUATION = /[.,;:!?'")\]}]+$/;

/**
 * Some sources store the description entity-escaped (&lt;p&gt;...), which would otherwise
 * show the tags as text. Unescape it when it holds escaped tags but no real ones; twice at
 * most, for double-escaped text.
 */
function unescapeHtml(text: string): string {
  let result = text;
  for (let i = 0; i < 2 && !REAL_TAG.test(result) && ESCAPED_TAG.test(result); i++) {
    result = new DOMParser().parseFromString(result, 'text/html').documentElement.textContent ?? '';
  }
  return result;
}

/** Plain text keeps its paragraphs and line breaks. */
function plainTextToHtml(text: string): string {
  return text
    .trim()
    .split(/\r?\n\s*\r?\n/)
    .map(paragraph => `<p>${paragraph.replace(/\r?\n/g, '<br>')}</p>`)
    .join('');
}

export function defangUrl(url: string): string {
  const schemeMatch = url.match(/^([a-z]+):\/\//i);
  const scheme = schemeMatch ? schemeMatch[1] : '';
  const rest = schemeMatch ? url.slice(schemeMatch[0].length) : url;
  const hostEnd = rest.search(/[/?#]/);
  const host = hostEnd === -1 ? rest : rest.slice(0, hostEnd);
  const path = hostEnd === -1 ? '' : rest.slice(hostEnd);
  const defangedScheme = scheme ? scheme.toLowerCase().replace(/^http/, 'hxxp').replace(/^ftp$/, 'fxp') + '[:]//' : '';
  return defangedScheme + host.replace(/\./g, '[.]') + path;
}

function defangText(text: string): string {
  return text.replace(URL_IN_TEXT, match => {
    const trailing = match.match(TRAILING_PUNCTUATION)?.[0] ?? '';
    const url = trailing ? match.slice(0, -trailing.length) : match;
    return defangUrl(url) + trailing;
  });
}

function comparableUrl(url: string): string {
  return url.trim().toLowerCase().replace(/^(?:(?:https?|ftp):\/\/)?(?:www\.)?/, '').replace(/\/+$/, '');
}

/** Replaces each link with its contents, followed by its target when the text doesn't already show it. */
function unwrapLinks(root: DocumentFragment): void {
  root.querySelectorAll('a').forEach(link => {
    const href = (link.getAttribute('href') ?? '').trim();
    const text = link.textContent ?? '';
    const parent = link.parentNode;
    if (!parent) return;
    while (link.firstChild) parent.insertBefore(link.firstChild, link);
    if (LINK_HREF.test(href) && !comparableUrl(text).includes(comparableUrl(href))) {
      parent.insertBefore(link.ownerDocument.createTextNode(` (${href})`), link);
    }
    parent.removeChild(link);
  });
}

function defangTextNodes(root: Node): void {
  const walker = (root.ownerDocument ?? document).createTreeWalker(root, NodeFilter.SHOW_TEXT);
  const nodes: Text[] = [];
  while (walker.nextNode()) nodes.push(walker.currentNode as Text);
  for (const node of nodes) {
    const defanged = defangText(node.data);
    if (defanged !== node.data) node.data = defanged;
  }
}

function stripAttributes(root: DocumentFragment): void {
  root.querySelectorAll('*').forEach(el => {
    for (const name of el.getAttributeNames()) el.removeAttribute(name);
  });
}

function toSafeFragment(description: string | null | undefined): DocumentFragment | null {
  if (!description || !description.trim()) return null;
  const unescaped = unescapeHtml(description);
  const html = REAL_TAG.test(unescaped) ? unescaped : plainTextToHtml(unescaped);
  const fragment = DOMPurify.sanitize(html, {
    ALLOWED_TAGS: [...SIMPLE_TAGS, 'a'],
    ALLOWED_ATTR: ['href'],
    RETURN_DOM_FRAGMENT: true,
  });
  if (!fragment) return null;
  unwrapLinks(fragment);
  stripAttributes(fragment);
  defangTextNodes(fragment);
  return fragment;
}

/** A book description as safe HTML with simple formatting only and no followable links. */
export function formatDescription(description: string | null | undefined): string {
  const fragment = toSafeFragment(description);
  if (!fragment) return '';
  const container = document.createElement('div');
  container.appendChild(fragment);
  return container.innerHTML;
}

/** A book description as plain text (for previews), with its URLs defanged. */
export function descriptionToPlainText(description: string | null | undefined): string {
  const fragment = toSafeFragment(description);
  if (!fragment) return '';
  const parts: string[] = [];
  const walk = (node: Node) => {
    if (node.nodeType === Node.TEXT_NODE) {
      parts.push((node as Text).data);
      return;
    }
    const tag = node.nodeType === Node.ELEMENT_NODE ? (node as Element).tagName.toLowerCase() : '';
    if (BLOCK_TAGS.has(tag)) parts.push('\n');
    node.childNodes.forEach(walk);
    if (BLOCK_TAGS.has(tag)) parts.push('\n');
  };
  walk(fragment);
  return parts.join('').replace(/[ \t]+/g, ' ').replace(/\s*\n\s*/g, '\n').replace(/\n{2,}/g, '\n').trim();
}
