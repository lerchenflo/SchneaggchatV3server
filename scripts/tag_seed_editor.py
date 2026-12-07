#!/usr/bin/env python3
"""Small local web page to add, edit, reorder and delete the entries of the tag seed (seed/tags.json).

Usage: python3 scripts/tag_seed_editor.py [port]      (default 8765, stop with Ctrl+C)

Every action is checked with the rules of TagSeedService and written to the file right away, one
entry per line, so git shows and undoes it. Changes made to the file outside show up in the open page. Only reachable from this computer. Standard library only.
"""

import hashlib
import json
import re
import sys
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SEED_FILE = Path(__file__).resolve().parent.parent / "src/main/resources/seed/tags.json"

# The same limits as TagService, TagCatalog and TagGroupRules
SLUG = re.compile(r"[a-z0-9]+(-[a-z0-9]+)*")
MAX_LENGTH = 40
MAX_TAG_DEPTH = 2
NAMES = ("nameEn", "nameDe", "nameIt", "nameDeAt")
RULE_DEFAULTS = {
    "kind": "NORMAL", "selection": "MANY", "levels": True, "userCreatable": True,
    "defaultVisibility": "PUBLIC", "forProfile": True, "forEvents": True,
}
RULE_VALUES = {
    "kind": ("NORMAL", "RELATIONSHIP", "LOOKING_FOR", "GENDER"),
    "selection": ("ONE", "MANY"),
    "defaultVisibility": ("PUBLIC", "FRIENDS_AND_GROUPS", "FRIENDS"),
}
FIXED_SELECTION = {"RELATIONSHIP": "ONE", "LOOKING_FOR": "MANY", "GENDER": "ONE"}

# Ids the server code points at: the EventType migration in MainController, the default event type
# and the fixed groups
REQUIRED_IDS = (
    "sport", "food", "beer", "motor", "animals", "horse-riding", "party", "games", "media", "movies",
    "trip", "outdoor", "work", "other", "relationship", "looking-for", "gender",
)


def clean(entry):
    """The entry with trimmed names, without empty ones, keys in the order of the file."""
    result = {"id": entry.get("id") or "", "parentId": entry.get("parentId") or None}
    for key in NAMES:
        name = (entry.get(key) or "").strip()
        if name:
            result[key] = name
    if entry.get("group") is not None:
        result["group"] = entry["group"]
    return result


def rule_problem(group):
    for key, value in group.items():
        if key not in RULE_DEFAULTS:
            return f"unknown rule {key}"
        if value not in RULE_VALUES[key] if key in RULE_VALUES else not isinstance(value, bool):
            return f"invalid value for {key}"
    rules = {**RULE_DEFAULTS, **group}
    if rules["kind"] == "NORMAL":
        return None if rules["forProfile"] or rules["forEvents"] else "a group must be for the profile, events or both"
    fixed = {"selection": FIXED_SELECTION[rules["kind"]], "levels": False, "userCreatable": False,
             "forProfile": True, "forEvents": False}
    return None if all(rules[key] == value for key, value in fixed.items()) else f"a {rules['kind']} group is fixed"


def find_problems(entries):
    problems = []
    by_id = {}
    for entry in entries:
        if entry["id"] in by_id:
            problems.append(f"{entry['id']}: id already used")
        by_id[entry["id"]] = entry

    for entry in entries:
        def problem(text):
            problems.append(f"{entry['id'] or '(no id)'}: {text}")

        if not SLUG.fullmatch(entry["id"]) or len(entry["id"]) > MAX_LENGTH:
            problem(f"invalid id (lowercase letters, digits and dashes, at most {MAX_LENGTH})")
        if "nameEn" not in entry:
            problem("English name required")
        if "nameDeAt" in entry and "nameDe" not in entry:
            problem("Vorarlbergerisch needs a German name")
        for key in NAMES:
            name = entry.get(key, "")
            if len(name) > MAX_LENGTH or "\n" in name or "\r" in name:
                problem(f"{key} must be one line with at most {MAX_LENGTH} characters")

        if entry["parentId"] is None:
            text = rule_problem(entry["group"]) if "group" in entry else "a group needs its rules"
            if text:
                problem(text)
            continue

        if "group" in entry:
            problem("only groups have rules")
        depth, root = 0, entry
        while root and root["parentId"] is not None and depth <= MAX_TAG_DEPTH:
            depth, root = depth + 1, by_id.get(root["parentId"])
        if root is None:
            problem("parent not found")
        elif depth > MAX_TAG_DEPTH:
            problem("too deep: group, branch, tag at most")
        else:
            rules = {**RULE_DEFAULTS, **root.get("group", {})}
            if rules["kind"] != "NORMAL" and depth > 1:
                problem(f"entries of {root['id']} stay directly below it")
            if not rules["forProfile"]:
                problem(f"{root['id']} is not for the profile, so it has no tags")

    problems += [f"{id}: used by the server code, can not be removed" for id in REQUIRED_IDS if id not in by_id]
    if {entry["id"] for entry in entries if entry["parentId"] == "gender"} != {"male", "female", "non-binary"}:
        problems.append("gender: has exactly the entries male, female and non-binary")
    return problems


def read_seed():
    raw = SEED_FILE.read_bytes()
    return {"version": hashlib.sha256(raw).hexdigest(), "entries": json.loads(raw)}


def write_seed(entries):
    lines = ",\n".join("  " + json.dumps(entry, ensure_ascii=False) for entry in entries)
    SEED_FILE.write_bytes(f"[\n{lines}\n]\n".encode())


class Handler(BaseHTTPRequestHandler):
    def is_local(self):
        """Refuses other websites open in the same browser (foreign Origin, or a host name pointing here)."""
        hosts = {f"{name}:{self.server.server_port}" for name in ("127.0.0.1", "localhost")}
        origin = self.headers.get("Origin")
        return self.headers.get("Host") in hosts and (origin is None or origin.removeprefix("http://") in hosts)

    def answer(self, status, body, content_type="application/json"):
        data = body.encode() if isinstance(body, str) else json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", f"{content_type}; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if not self.is_local():
            self.answer(403, {"problems": ["Only local"]})
        elif self.path == "/":
            self.answer(200, PAGE, "text/html")
        elif self.path == "/seed":
            self.answer(200, read_seed())
        else:
            self.answer(404, {"problems": ["Not found"]})

    def do_POST(self):
        if not self.is_local() or self.path != "/seed":
            return self.answer(403, {"problems": ["Only local"]})
        request = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
        if request["version"] != read_seed()["version"]:
            return self.answer(409, {"problems": ["tags.json was changed outside the editor. Reload the page."]})
        entries = [clean(entry) for entry in request["entries"]]
        problems = find_problems(entries)
        if problems:
            return self.answer(400, {"problems": problems})
        write_seed(entries)
        self.answer(200, read_seed())

    def log_message(self, *args):
        pass


PAGE = r"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width">
<title>Tag seed editor</title>
<style>
  :root { color-scheme: light dark; font: 15px system-ui, sans-serif; }
  body { margin: 0; display: grid; grid-template-columns: 1fr 340px; gap: 24px; padding: 16px; }
  .bar { display: flex; gap: 8px; margin-bottom: 8px; }
  #search { flex: 1; }
  .row { display: flex; gap: 4px; align-items: center; padding: 2px 4px; border-bottom: 1px solid #8883; }
  .row.group { font-weight: 600; margin-top: 10px; }
  .below { margin-left: 15px; padding-left: 12px; border-left: 1px solid #8886; }
  .toggle { width: 24px; padding: 0; background: none; border: 0; cursor: pointer; }
  .chart { display: flex; flex-wrap: wrap; gap: 10px 12px; align-items: flex-start; font-size: 12px; line-height: 1.25; }
  .chart button { font: inherit; color: inherit; background: none; border: 0; border-radius: 3px; padding: 1px 4px; cursor: pointer; white-space: nowrap; }
  .chart button:hover { background: #8883; }
  .chart button.selected { background: #48f6; }
  .tree { display: flex; flex-direction: column; align-items: center; }
  .chart .top { font-weight: 700; background: #8883; padding: 2px 8px; }
  .chart .branch { font-weight: 600; background: #8882; }
  .tree > .top:not(:last-child)::after { content: ''; position: absolute; left: 50%; top: 100%; height: 5px; border-left: 1px solid #888; }
  .tree > .top { position: relative; }
  .layer { display: flex; gap: 4px; margin-top: 5px; border-top: 1px solid #888; padding-top: 3px; }
  .column { display: flex; flex-direction: column; align-items: flex-start; }
  .leaves { display: flex; flex-direction: column; align-items: flex-start; }
  .branch + .leaves { margin-left: 5px; border-left: 1px solid #8886; }
  .row.selected { background: #48f3; }
  .name { flex: 1; text-align: left; background: none; border: 0; font: inherit; color: inherit; cursor: pointer; }
  .id, .hint { color: #888; font-weight: 400; font-size: 13px; }
  form { position: sticky; top: 16px; align-self: start; display: grid; gap: 10px; }
  form h2 { margin: 0; font-size: 18px; }
  label { display: grid; gap: 2px; }
  label.check { display: flex; gap: 6px; }
  fieldset { display: grid; gap: 8px; }
  input, select, button { font: inherit; }
  #status { white-space: pre-line; margin: 0; }
  #status.error { color: #d33; }
  [hidden] { display: none !important; }
  @media (max-width: 800px) { body { grid-template-columns: 1fr; } form { order: -1; position: static; } }
</style>
</head>
<body>
<main>
  <div class="bar">
    <input id="search" type="search" placeholder="Search name or id" aria-label="Search name or id">
    <button id="view" type="button"></button>
    <button id="collapse" type="button">Collapse all</button>
    <button id="expand" type="button">Expand all</button>
    <button id="new-group" type="button">New group</button>
    <button id="new-tag" type="button">New tag</button>
  </div>
  <div id="list"></div>
</main>
<form id="form" autocomplete="off">
  <h2 id="title"></h2>
  <label>English (required)<input name="nameEn" maxlength="40" required></label>
  <label>German<input name="nameDe" maxlength="40"></label>
  <label>Italian<input name="nameIt" maxlength="40"></label>
  <label>Vorarlbergerisch (only with German)<input name="nameDeAt" maxlength="40"></label>
  <label>Id<input name="id" maxlength="40" required pattern="[a-z0-9]+(-[a-z0-9]+)*" title="lowercase letters, digits and dashes"></label>
  <label id="parent">Below<select name="parentId"></select></label>
  <fieldset id="rules">
    <legend>Group rules</legend>
    <span id="fixed" class="hint">Fixed group: the rules are set by the server.</span>
    <label>Selection per user<select name="selection"><option>MANY</option><option>ONE</option></select></label>
    <label>Default visibility<select name="defaultVisibility">
      <option>PUBLIC</option><option>FRIENDS_AND_GROUPS</option><option>FRIENDS</option></select></label>
    <label class="check"><input type="checkbox" name="levels">With levels</label>
    <label class="check"><input type="checkbox" name="userCreatable">Users may add tags</label>
    <label class="check"><input type="checkbox" name="forProfile">For the profile</label>
    <label class="check"><input type="checkbox" name="forEvents">For events</label>
  </fieldset>
  <div class="bar"><button id="save">Save</button><button id="delete" type="button">Delete</button></div>
  <p id="status" role="status"></p>
</form>
<script>
const DEFAULTS = {selection: 'MANY', defaultVisibility: 'PUBLIC', levels: true, userCreatable: true, forProfile: true, forEvents: true}
const $ = id => document.getElementById(id)
const form = $('form'), field = form.elements
let entries = [], version = '', selected = null, isGroup = false, busy = false, dirty = false
const collapsed = new Set()
let chart = localStorage.getItem('view') !== 'list'

const find = id => entries.find(e => e.id === id)
const children = id => entries.filter(e => e.parentId === id)
const label = e => e.nameDe ?? e.nameEn
const kindOf = group => group.group?.kind ?? 'NORMAL'
// An entry with everything below it. Groups stand alone: in the file all groups come first, their tags later
const block = e => e.parentId === null ? [e] : [e, ...children(e.id).flatMap(block)]

function status(text, error = false) {
  $('status').textContent = text
  $('status').className = error ? 'error' : ''
}

// Writes the changed list; on a problem the old one stays
async function store(changed, message) {
  if (busy) return false
  busy = true
  try {
    const response = await fetch('/seed', {method: 'POST', headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({version, entries: changed})})
    const answer = await response.json()
    if (!response.ok) { status(answer.problems.join('\n'), true); return false }
    entries = answer.entries
    version = answer.version
    status(message)
    return true
  } catch (e) {
    status('Not saved, is the script still running? ' + e.message, true)
    return false
  } finally {
    busy = false
  }
}

// `rest` with `moved` as the last entries below parentId
function insertLast(rest, moved, parentId) {
  const siblings = rest.filter(e => e.parentId === parentId)
  const below = siblings.length ? block(siblings.at(-1)) : []
  const parent = rest.find(e => e.id === parentId)
  const after = below.length ? below : parent?.parentId ? [parent] : []
  const last = Math.max(...after.map(e => rest.indexOf(e)))
  return after.length ? rest.toSpliced(last + 1, 0, ...moved) : [...rest, ...moved]
}

async function reorder(entry, step) {
  const siblings = children(entry.parentId)
  const other = siblings[siblings.indexOf(entry) + step]
  if (!other) return
  const moved = block(entry)
  const rest = entries.filter(e => !moved.includes(e))
  const at = step < 0 ? rest.indexOf(other) : Math.max(...block(other).map(e => rest.indexOf(e))) + 1
  if (await store(rest.toSpliced(at, 0, ...moved), 'Moved ' + entry.id)) renderList()
}

function button(text, label, onclick, disabled = false) {
  const b = document.createElement('button')
  Object.assign(b, {type: 'button', textContent: text, title: label, ariaLabel: label, onclick, disabled})
  return b
}

const canHaveTags = e => {
  const parent = e.parentId && find(e.parentId)
  if (!parent) return kindOf(e) !== 'GENDER' && e.group?.forProfile !== false
  return parent.parentId === null && kindOf(parent) === 'NORMAL'
}

function box(className, ...content) {
  const div = document.createElement('div')
  div.className = className
  div.append(...content)
  return div
}

// A group from the top down: the group, its branches side by side (tags without a branch share the last column), their tags
function tree(group, shown) {
  const item = (e, className = '') => {
    const b = button(label(e), 'Edit ' + e.id, () => edit(e.id))
    b.className = className + (e.id === selected ? ' selected' : '')
    return b
  }
  const below = children(group.id).filter(shown)
  const isBranch = e => children(e.id).length > 0
  const columns = below.filter(isBranch).map(branch =>
    box('column', item(branch, 'branch'), box('leaves', ...children(branch.id).filter(shown).map(e => item(e)))))
  const loose = below.filter(e => !isBranch(e))
  if (loose.length) columns.push(box('column', ...loose.map(e => item(e))))
  return box('tree', item(group, 'top'), ...(columns.length ? [box('layer', ...columns)] : []))
}

function renderList() {
  const query = $('search').value.trim().toLowerCase()
  const matches = e => [e.id, e.nameEn, e.nameDe, e.nameIt, e.nameDeAt].some(t => t?.toLowerCase().includes(query))
  const shown = e => matches(e) || children(e.id).some(shown)
  $('view').textContent = chart ? 'List view' : 'Tree view'
  $('collapse').hidden = $('expand').hidden = chart
  $('list').className = chart ? 'chart' : ''
  if (chart) return $('list').replaceChildren(...children(null).filter(shown).map(group => tree(group, shown)))

  // The row of an entry and, unless collapsed, everything below it. A search opens all matches
  const node = e => {
    const row = document.createElement('div')
    row.className = 'row' + (e.parentId ? '' : ' group') + (e.id === selected ? ' selected' : '')
    const below = children(e.id)
    const open = query !== '' || !collapsed.has(e.id)
    const toggle = button(below.length ? (open ? '▾' : '▸') : '', (open ? 'Collapse ' : 'Expand ') + e.id, () => {
      if (!collapsed.delete(e.id)) collapsed.add(e.id)
      renderList()
    }, !below.length || query !== '')
    toggle.className = 'toggle'
    toggle.ariaExpanded = below.length ? String(open) : null
    const name = button(label(e) + ' ', 'Edit ' + e.id, () => edit(e.id))
    name.className = 'name'
    const id = document.createElement('span')
    id.className = 'id'
    id.textContent = e.id + (below.length ? ' (' + below.length + ')' : '')
    name.append(id)
    const siblings = children(e.parentId)
    row.append(toggle, name)
    if (canHaveTags(e)) row.append(button('+', 'Add a tag below ' + e.id, () => create(false, e.id)))
    row.append(button('↑', 'Move up ' + e.id, () => reorder(e, -1), e === siblings[0]),
               button('↓', 'Move down ' + e.id, () => reorder(e, 1), e === siblings.at(-1)))
    if (!open || !below.length) return [row]
    return [row, box('below', ...below.filter(shown).flatMap(node))]
  }
  $('list').replaceChildren(...children(null).filter(shown).flatMap(node))
}

function fill(entry, title) {
  isGroup = entry.parentId === null
  dirty = false
  $('title').textContent = title
  for (const key of ['id', 'nameEn', 'nameDe', 'nameIt', 'nameDeAt']) field[key].value = entry[key] ?? ''
  field.id.readOnly = selected !== null
  $('delete').hidden = selected === null

  $('parent').hidden = isGroup
  const options = []
  const offer = (e, depth) => {
    const fits = canHaveTags(e) && e.id !== selected && !(e.parentId && selected && children(selected).length)
    if (fits || e.id === entry.parentId) options.push(new Option(' '.repeat(depth * 4) + label(e), e.id))
    children(e.id).forEach(child => offer(child, depth + 1))
  }
  children(null).forEach(e => offer(e, 0))
  field.parentId.replaceChildren(...options)
  if (entry.parentId) field.parentId.value = entry.parentId

  const fixed = isGroup && kindOf(entry) !== 'NORMAL'
  $('rules').hidden = !isGroup
  $('rules').disabled = fixed
  $('fixed').hidden = !fixed
  for (const [key, standard] of Object.entries(DEFAULTS)) {
    const value = entry.group?.[key] ?? standard
    if (typeof standard === 'boolean') field[key].checked = value
    else field[key].value = value
  }
  renderList()
}

function edit(id) {
  selected = id
  status('')
  fill(find(id), 'Edit ' + id)
}

function create(group, parentId) {
  selected = null
  status('')
  for (let e = find(parentId); e; e = find(e.parentId)) collapsed.delete(e.id)
  fill({parentId: group ? null : parentId}, group ? 'New group' : 'New tag')
  field.nameEn.focus()
}

// Only rules that differ from the server defaults are written; unchanged ones stay as they are
function readRules(old) {
  const group = {kind: 'NORMAL', ...old}
  if (group.kind !== 'NORMAL') return old
  for (const [key, standard] of Object.entries(DEFAULTS)) {
    const value = typeof standard === 'boolean' ? field[key].checked : field[key].value
    if (value === (group[key] ?? standard)) continue
    if (value === standard) delete group[key]
    else group[key] = value
  }
  return group
}

form.onsubmit = async event => {
  event.preventDefault()
  const old = selected === null ? null : find(selected)
  const entry = {id: field.id.value, parentId: isGroup ? null : field.parentId.value}
  for (const key of ['nameEn', 'nameDe', 'nameIt', 'nameDeAt']) entry[key] = field[key].value
  if (isGroup) entry.group = readRules(old?.group)

  let changed
  if (old && old.parentId === entry.parentId) {
    changed = entries.map(e => e === old ? entry : e)
  } else {
    const moved = old ? block(old) : []
    changed = insertLast(entries.filter(e => !moved.includes(e)), [entry, ...moved.slice(1)], entry.parentId)
  }
  if (!await store(changed, 'Saved ' + entry.id)) return
  if (old) {
    fill(find(entry.id), 'Edit ' + entry.id)
  } else {
    // Ready for the next one at the same place
    const message = $('status').textContent
    create(isGroup, entry.parentId)
    status(message)
  }
}

$('delete').onclick = async () => {
  const id = selected
  if (children(id).length) return status(id + ' still has tags below it. Move or delete them first.', true)
  if (!confirm('Delete ' + id + ' from the seed?')) return
  const parentId = find(id).parentId
  if (!await store(entries.filter(e => e.id !== id), 'Deleted ' + id)) return
  const message = $('status').textContent
  create(parentId === null, parentId)
  status(message)
}

// The id follows the English name until it is typed by hand
let idTyped = false
const slug = text => text.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase()
  .replace(/[^a-z0-9]+/g, '-').slice(0, 40).replace(/^-+|-+$/g, '')
field.id.oninput = () => { idTyped = field.id.value !== '' }
field.nameEn.oninput = () => {
  if (selected !== null) return
  if (field.id.value === '') idTyped = false
  if (!idTyped) field.id.value = slug(field.nameEn.value)
}

form.addEventListener('input', () => { dirty = true })

// Shows changes made to the file outside the page; text being typed in the form stays
async function refresh() {
  const before = version
  if (busy || !before) return
  const answer = await fetch('/seed').then(r => r.json()).catch(() => null)
  if (!answer || busy || version !== before || answer.version === before) return
  const old = JSON.stringify(selected && find(selected))
  entries = answer.entries
  version = answer.version
  const current = selected && find(selected)
  if (selected && !current) {
    const id = selected
    create(false, 'sport')
    return status(id + ' was deleted outside the page')
  }
  if (dirty) {
    renderList()
    const same = JSON.stringify(current) === old
    return status(same ? 'List updated from the file' : selected + ' was changed outside the page. Saving overwrites that.', !same)
  }
  const parentId = isGroup ? null : find(field.parentId.value) ? field.parentId.value : 'sport'
  fill(current || {parentId}, $('title').textContent)
  status('List updated from the file')
}
setInterval(refresh, 1500)

$('search').oninput = renderList
$('view').onclick = () => {
  chart = !chart
  localStorage.setItem('view', chart ? 'tree' : 'list')
  renderList()
}
$('collapse').onclick = () => { entries.filter(e => children(e.id).length).forEach(e => collapsed.add(e.id)); renderList() }
$('expand').onclick = () => { collapsed.clear(); renderList() }
$('new-group').onclick = () => create(true)
$('new-tag').onclick = () => {
  const current = selected && find(selected)
  create(false, current ? (canHaveTags(current) ? current.id : current.parentId ?? 'sport') : field.parentId.value || 'sport')
}

fetch('/seed').then(r => r.json()).then(answer => {
  entries = answer.entries
  version = answer.version
  create(false, 'sport')
}).catch(e => status('Could not load tags.json: ' + e.message, true))
</script>
</body>
</html>
"""


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    url = f"http://localhost:{port}/"
    print(f"Tag seed editor: {url} (Ctrl+C stops it)")
    webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
