// Classifies an AsyncAPI diff for AP-22 (additive only) and exits 1 on a breaking change.
// Input on stdin: the JSON of `asyncapi diff OLD NEW --type all -f json --no-error`.
// The AsyncAPI CLI leaves payload changes "unclassified", so this script applies the rule itself:
//   any remove is breaking; any edit is breaking unless it only touches documentation;
//   an add is breaking only when it makes a payload field required.
// Zero dependencies, Node 22.
import { readFileSync } from 'node:fs';

const label = process.argv[2] ?? 'asyncapi.yaml';
const raw = readFileSync(0, 'utf8').trim();
const changes = raw ? (JSON.parse(raw).changes ?? []) : [];

const ignored = (path) =>
  path.startsWith('/info/') ||
  /\/x-parser-[^/]+/.test(path) ||
  /\/(description|summary|title|examples|externalDocs)(\/|$)/.test(path);

const breaking = changes.filter(({ action, path }) => {
  if (ignored(path)) return false;
  if (action === 'remove' || action === 'edit') return true;
  if (action === 'add') return /\/payload(\/.*)?\/required\//.test(path);
  return false;
});

if (breaking.length === 0) {
  console.log(`${label}: no breaking event change (${changes.length} change(s) checked)`);
  process.exit(0);
}
console.error(`${label}: ${breaking.length} breaking event change(s); add a new event type version instead (AP-22):`);
for (const { action, path } of breaking) console.error(`  ${action} ${path}`);
process.exit(1);
