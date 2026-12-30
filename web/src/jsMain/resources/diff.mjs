// Line diff of the component layer (ui/DiffView.kt): only `structuredPatch` of jsdiff (BSD-3-Clause) is imported, so
// that webpack leaves the rest of the package out.
import { structuredPatch } from 'diff';

/** The hunks of a unified diff with `context` unchanged lines around each change: `{ oldStart, newStart, lines }`, lines prefixed `+`, `-` or a space. */
export function unifiedDiff(before, after, context) {
  return structuredPatch('', '', before, after, '', '', { context }).hunks;
}
