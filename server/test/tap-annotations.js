// For GitHub Actions: turns each failed test in a TAP file into an ::error annotation
// (title = the test name, text = the first lines of the error), so a failed run shows why.
const fs = require('fs');
const lines = fs.readFileSync(process.argv[2] || 'tap.txt', 'utf8').split('\n');
let shown = 0;
for (let i = 0; i < lines.length && shown < 25; i++) {
  const m = lines[i].match(/^\s*not ok \d+ - (.*)$/);
  if (!m) continue;
  const detail = [];
  for (let j = i + 1; j < lines.length && j < i + 40; j++) {
    if (/^\s*(not )?ok \d+ /.test(lines[j])) break;
    const t = lines[j].trim();
    if (/^(error|expected|actual|message|code|location):/.test(t) || /^(at |Error|AssertionError)/.test(t) || detail.length && detail.length < 6) detail.push(t);
    if (detail.length >= 8) break;
  }
  const text = detail.join(' | ').replace(/%/g, '%25').replace(/\r?\n/g, ' ').slice(0, 900);
  console.log(`::error title=${m[1].replace(/[:,]/g, ' ').slice(0, 120)}::${text}`);
  shown++;
}
