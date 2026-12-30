// The code editor of the component layer (ui/CodeEditor.kt): CodeMirror 6 assembled from its packages with ES
// imports, so that webpack bundles only what is used. Colors are the design tokens of theme.css, as CSS variables:
// a theme switch repaints the editor without a transaction.
import { Annotation, Compartment, EditorState, Prec } from '@codemirror/state';
import {
  Decoration, EditorView, MatchDecorator, ViewPlugin, drawSelection, highlightActiveLine, highlightActiveLineGutter,
  keymap, lineNumbers,
} from '@codemirror/view';
import { defaultKeymap, history, historyKeymap, isolateHistory } from '@codemirror/commands';
import { HighlightStyle, bracketMatching, indentOnInput, syntaxHighlighting } from '@codemirror/language';
import { search, searchKeymap } from '@codemirror/search';
import { PostgreSQL, SQLDialect, sql } from '@codemirror/lang-sql';
import { yaml } from '@codemirror/lang-yaml';
import { highlightCode, tagHighlighter, tags } from '@lezer/highlight';

// lang-sql has no ClickHouse dialect. This one has the lexical rules of `SqlSyntax` for ClickHouse in `core`
// (backslash escapes, backtick and double-quote identifiers, `#` and `//` comments) and the standard SQL words.
const ClickHouse = SQLDialect.define({
  backslashEscapes: true, hashComments: true, slashComments: true, identifierQuotes: '"`',
});

// Those of `SqlSyntax` for BigQuery: `"…"` is a string, `#` starts a comment, only backticks quote an identifier.
const BigQuery = SQLDialect.define({
  backslashEscapes: true, hashComments: true, doubleQuotedStrings: true, identifierQuotes: '`',
});

const languages = {
  postgresql: () => sql({ dialect: PostgreSQL }),
  clickhouse: () => sql({ dialect: ClickHouse }),
  bigquery: () => sql({ dialect: BigQuery }),
  yaml,
};

// `{{name}}` of contract 03 §2, wherever it is written.
const placeholders = new MatchDecorator({
  regexp: /\{\{\s*[a-z][a-z0-9_]*\s*\}\}/g,
  decoration: Decoration.mark({ class: 'cm-placeholder-variable' }),
});
const placeholderHighlighting = ViewPlugin.fromClass(
  class {
    constructor(view) { this.decorations = placeholders.createDeco(view); }
    update(update) { this.decorations = placeholders.updateDeco(update, this.decorations); }
  },
  { decorations: (plugin) => plugin.decorations },
);

const syntaxColors = [
  { tag: [tags.keyword, tags.operatorKeyword], color: 'var(--code-keyword)' },
  { tag: [tags.string, tags.special(tags.string)], color: 'var(--code-string)' },
  { tag: [tags.number, tags.bool, tags.null], color: 'var(--code-number)' },
  { tag: [tags.typeName, tags.standard(tags.name)], color: 'var(--code-type)' },
  { tag: [tags.definition(tags.propertyName), tags.propertyName], color: 'var(--code-property)' },
  { tag: tags.comment, color: 'var(--color-fg-3)', fontStyle: 'italic' },
];
const highlighting = syntaxHighlighting(HighlightStyle.define(syntaxColors));

const theme = EditorView.theme({
  '&': { height: '100%', color: 'var(--color-fg)', backgroundColor: 'var(--color-surface)', fontSize: 'var(--text-sm)' },
  '&.cm-focused': { outline: 'none' },
  '.cm-scroller': { fontFamily: 'var(--font-mono)', lineHeight: 'var(--text-sm--line-height)' },
  '.cm-content': { caretColor: 'var(--color-fg)', padding: '8px 0' },
  '.cm-cursor, .cm-dropCursor': { borderLeftColor: 'var(--color-fg)' },
  '.cm-gutters': { backgroundColor: 'var(--color-surface)', color: 'var(--color-fg-4)', border: 'none' },
  '.cm-lineNumbers .cm-gutterElement': { padding: '0 8px 0 12px' },
  '.cm-activeLine, .cm-activeLineGutter': { backgroundColor: 'var(--color-fill)' },
  '.cm-activeLineGutter': { color: 'var(--color-fg-2)' },
  '&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground, .cm-selectionBackground': {
    backgroundColor: 'var(--color-fill-strong)',
  },
  '&.cm-focused .cm-matchingBracket': { backgroundColor: 'var(--color-fill-strong)', outline: '1px solid var(--color-line-strong)' },
  '.cm-placeholder-variable, .cm-placeholder-variable span': { color: 'var(--code-variable)' },
  '.cm-placeholder-variable': { backgroundColor: 'var(--color-fill)', borderRadius: '3px' },
  // The search panel (Mod-f): the browser's own find sees only the lines CodeMirror has drawn, never the whole text.
  '.cm-panels': { backgroundColor: 'var(--color-surface-raised)', color: 'var(--color-fg)' },
  '.cm-panels.cm-panels-top': { borderBottom: '1px solid var(--color-line)' },
  '.cm-panels.cm-panels-bottom': { borderTop: '1px solid var(--color-line)' },
  '.cm-textfield': {
    backgroundColor: 'var(--color-surface)', color: 'var(--color-fg)', border: '1px solid var(--color-line-strong)',
    borderRadius: 'var(--radius-field)',
  },
  '.cm-button': {
    backgroundImage: 'none', backgroundColor: 'var(--color-fill)', color: 'var(--color-fg)',
    border: '1px solid var(--color-line-strong)', borderRadius: 'var(--radius-control)',
  },
  '.cm-searchMatch': { backgroundColor: 'var(--color-fill-strong)', outline: '1px solid var(--color-line-strong)' },
  '.cm-searchMatch-selected, .cm-searchMatch-selected span': { backgroundColor: 'var(--color-accent)', color: 'var(--color-on-accent)' },
});

// The one-line variant (the logs page's SQL condition): no gutter, and a line centered in a 30 px control.
const singleLineTheme = EditorView.theme({
  '.cm-content': { padding: '5px 0' },
  '.cm-scroller': { overflowX: 'auto' },
});

// What a paste of several lines becomes: one line, the cursor after it. Enter itself runs the search instead.
const flattened = EditorState.transactionFilter.of((transaction) => {
  if (!transaction.docChanged || !transaction.newDoc.toString().includes('\n')) return transaction;
  const flat = transaction.newDoc.toString().replace(/\s*\n\s*/g, ' ');
  return [{ changes: { from: 0, to: transaction.startState.doc.length, insert: flat }, selection: { anchor: flat.length } }];
});

const external = Annotation.define();

// The same colors outside an editor: each rule's index stands for it as a "class", turned into an inline style.
const staticHighlighter = tagHighlighter(syntaxColors.map((rule, index) => ({ tag: rule.tag, class: String(index) })));
const placeholderPattern = /\{\{\s*[a-z][a-z0-9_]*\s*\}\}/g;

/**
 * Fills `parent` with `text` colored as the editor colors it — syntax of `language` (a key of `languages`) and
 * `{{name}}` placeholders — as spans, for a read-only text where an editor would be too much (a list of queries).
 */
export function highlight(parent, text, language) {
  const placeholders = [...text.matchAll(placeholderPattern)].map((match) => [match.index, match.index + match[0].length]);
  parent.replaceChildren();
  let at = 0;
  const put = (part, classes) => {
    // Split where a placeholder starts or ends, so that its own color wins over the syntax's.
    const cuts = new Set([0, part.length]);
    for (const [from, to] of placeholders) {
      if (from > at && from < at + part.length) cuts.add(from - at);
      if (to > at && to < at + part.length) cuts.add(to - at);
    }
    const sorted = [...cuts].sort((a, b) => a - b);
    for (let i = 0; i + 1 < sorted.length; i++) {
      const start = at + sorted[i];
      const piece = part.slice(sorted[i], sorted[i + 1]);
      const inPlaceholder = placeholders.some(([from, to]) => start >= from && start < to);
      const rules = classes ? classes.split(' ').map((index) => syntaxColors[Number(index)]) : [];
      if (!inPlaceholder && rules.length === 0) {
        parent.append(document.createTextNode(piece));
        continue;
      }
      const span = document.createElement('span');
      span.textContent = piece;
      if (inPlaceholder) span.style.color = 'var(--code-variable)';
      else for (const rule of rules) {
        span.style.color = rule.color;
        if (rule.fontStyle) span.style.fontStyle = rule.fontStyle;
      }
      parent.append(span);
    }
    at += part.length;
  };
  const tree = languages[language]().language.parser.parse(text);
  highlightCode(text, tree, staticHighlighter, put, () => put('\n', ''));
}

/**
 * Mounts an editor in `parent`. `language` is a key of `languages`. `onChange(text)` is called for every change of
 * the document except those of `setValue`; `onRun()` on Ctrl/Cmd+Enter returns whether it handled the key. With
 * `singleLine` the editor is one line: no gutter, Enter runs as well, and a paste of several lines becomes one.
 */
export function createEditor(parent, { value, language, label, readOnly, wrapLines, singleLine, dark, phrases, onChange, onRun }) {
  const compartments = {
    language: new Compartment(), label: new Compartment(), readOnly: new Compartment(), dark: new Compartment(), phrases: new Compartment(),
  };
  const labelled = (text) => EditorView.contentAttributes.of({ 'aria-label': text });

  const view = new EditorView({
    parent,
    state: EditorState.create({
      doc: value,
      extensions: [
        Prec.highest(keymap.of([{ key: 'Mod-Enter', run: () => onRun() }])),
        singleLine ? Prec.highest(keymap.of([{ key: 'Enter', run: () => onRun() }])) : [],
        singleLine ? [flattened, singleLineTheme] : [lineNumbers(), highlightActiveLine(), highlightActiveLineGutter()],
        drawSelection(), history(), indentOnInput(), bracketMatching(),
        singleLine ? [] : [search({ top: true }), keymap.of(searchKeymap)],
        keymap.of([...defaultKeymap, ...historyKeymap]),
        highlighting, placeholderHighlighting, theme,
        wrapLines ? EditorView.lineWrapping : [],
        compartments.language.of(languages[language]()),
        compartments.label.of(labelled(label)),
        compartments.readOnly.of(EditorState.readOnly.of(readOnly)),
        compartments.dark.of(EditorView.darkTheme.of(dark)),
        compartments.phrases.of(EditorState.phrases.of(phrases)),
        EditorView.updateListener.of((update) => {
          if (update.docChanged && !update.transactions.some((transaction) => transaction.annotation(external))) {
            onChange(update.state.doc.toString());
          }
        }),
      ],
    }),
  });
  const reconfigure = (compartment, extension) => view.dispatch({ effects: compartment.reconfigure(extension) });

  return {
    /**
     * Replaces the document unless it already is `text`, so that echoing `onChange` back never moves the cursor. The
     * replacement is one step of the undo history on its own, never joined with what was typed just before or after.
     */
    setValue(text) {
      if (text === view.state.doc.toString()) return;
      view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: text }, annotations: [external.of(true), isolateHistory.of('full')] });
    },
    setLanguage: (key) => reconfigure(compartments.language, languages[key]()),
    setLabel: (text) => reconfigure(compartments.label, labelled(text)),
    setReadOnly: (value) => reconfigure(compartments.readOnly, EditorState.readOnly.of(value)),
    setDark: (value) => reconfigure(compartments.dark, EditorView.darkTheme.of(value)),
    /** CodeMirror's own words (the search panel's), translated: an object from its English text to the text shown. */
    setPhrases: (value) => reconfigure(compartments.phrases, EditorState.phrases.of(value)),
    /** Replaces the selection (or inserts at the cursor) and gives the editor the focus; not while read-only. */
    insert(text) {
      if (view.state.readOnly) return;
      view.dispatch(view.state.replaceSelection(text), { scrollIntoView: true, userEvent: 'input' });
      view.focus();
    },
    /** Puts the cursor at a 1-based line and column (clamped to the document), scrolls there and focuses the editor. */
    goTo(line, column) {
      const at = view.state.doc.line(Math.min(Math.max(line, 1), view.state.doc.lines));
      view.dispatch({ selection: { anchor: Math.min(at.from + Math.max(column, 1) - 1, at.to) }, effects: EditorView.scrollIntoView(at.from, { y: 'center' }) });
      view.focus();
    },
    destroy: () => view.destroy(),
  };
}
