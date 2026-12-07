#!/usr/bin/env bash
#
# Read-only check of the chat-based migration (ChatBasedMigration) on a server. Run it on the
# host, in the folder with docker-compose.yml:      bash migration_check.sh
#
# Before the update: says what the migration will do and whether it would refuse to start.
# After the update:  checks the migrated data.
# It changes nothing: mongosh only finds, counts and aggregates (no $out / $merge), the media
# folders are only listed. Services: DB_SERVICE (default schneaggchat_db, database "db") and
# APP_SERVICE (default schneaggchatv3server, media in /app/images_messages and /app/audio_messages).

set -uo pipefail
DB_SERVICE="${DB_SERVICE:-schneaggchat_db}"
APP_SERVICE="${APP_SERVICE:-schneaggchatv3server}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

read -r -d '' JS <<'EOF'
const hx = (x) => x == null ? 'null' : (x.toHexString ? x.toHexString() : String(x));
const out = (s) => print('  ' + s);
let problems = 0;
const bad = (s) => { problems++; print('  PROBLEM ' + s); };
const names = db.getCollectionNames();
const count = (c, f) => names.includes(c) ? db.getCollection(c).countDocuments(f || {}) : 0;
const marker = db.migrations.findOne({_id: 'chat_based_v1'});
const users = new Set(db.users.find({}, {_id: 1}).toArray().map(u => hx(u._id)));
const pk = (a, b) => a < b ? a + ':' + b : b + ':' + a;
const counter = Number((db.counters.findOne({_id: 'messages'}) || {seq: 0}).seq);
const maxOf = (f) => { const m = db.messages.find({[f]: {$exists: true}}, {[f]: 1}).sort({[f]: -1}).limit(1).toArray()[0]; return m ? Number(m[f]) : 0; };

if (!marker && count('chats') === 0) {
  print('@MODE before');
  print('Database (old shape, not migrated yet)');
  const groups = db.groups.find({}, {deleted: 1}).toArray();
  const liveGroups = new Set(groups.filter(g => g.deleted !== true).map(g => hx(g._id)));
  out(`users ${users.size}, groups ${groups.length} (${groups.length - liveGroups.size} deleted), group member rows ${count('groupmembers')}`);
  const byStatus = db.friendships.aggregate([{$group: {_id: '$status', n: {$sum: 1}}}]).toArray().map(x => `${x._id} ${x.n}`).join(', ');
  out(`friendships: ${byStatus || 'none'}`);

  const pairs = new Set();
  let stale = 0;
  db.friendships.find({status: {$in: ['ACCEPTED', 'BLOCKED']}}, {userId1: 1, userId2: 1}).forEach(f => {
    const a = hx(f.userId1), b = hx(f.userId2);
    if (a !== b && users.has(a) && users.has(b)) pairs.add(pk(a, b)); else stale++;
  });
  let total = 0, self = 0, missingUser = 0, deadGroup = 0, noFlag = 0, noSendDate = 0, media = 0;
  db.messages.find({}, {senderId: 1, receiverId: 1, groupMessage: 1, msgType: 1, sendDate: 1, deleted: 1}).forEach(m => {
    total++;
    if (!m.sendDate) noSendDate++;
    const s = hx(m.senderId), r = hx(m.receiverId);
    let orphan = false;
    if (m.groupMessage === true) { if (!liveGroups.has(r)) { deadGroup++; orphan = true; } }
    else if (m.groupMessage !== false) { noFlag++; orphan = true; }
    else if (s === r) { self++; orphan = true; }
    else if (!users.has(s) || !users.has(r)) { missingUser++; orphan = true; }
    else pairs.add(pk(s, r));
    if (m.msgType === 'IMAGE' || m.msgType === 'AUDIO') { media++; print(`@M ${hx(m._id)} ${m.msgType} ${orphan ? 1 : 0} ${m.deleted === true ? 1 : 0}`); }
  });
  const orphans = self + missingUser + deadGroup + noFlag;
  out(`messages ${total} (${media} image/voice); deleted as orphans: ${orphans} (to oneself ${self}, deleted user ${missingUser}, deleted or missing group ${deadGroup}, no groupMessage flag ${noFlag})`);
  if (orphans > 1000 && orphans * 5 > total) bad(`more than 1000 orphans and more than 20 %: the start refuses`);
  out(`DIRECT chats to create: ${pairs.size} (ACCEPTED/BLOCKED friends + pairs that wrote); ${stale} ACCEPTED/BLOCKED rows get none (deleted user or oneself, that is fine)`);
  if (noSendDate) out(`messages without sendDate: ${noSendDate} (they get the oldest createdVersions)`);
  out(`message counter ${counter}, highest version ${maxOf('version')} (the migration raises the counter above both)`);
  out(`users with old pins: ${count('users', {'settings.pinnedChats.group': {$exists: true}})}, events with a group field: ${count('events', {groupId: {$exists: true}})}, SYSTEM messages with a sender: ${count('messages', {msgType: 'SYSTEM', senderId: {$ne: null}})}`);
  out(`expected run time: about ${Math.max(1, Math.round(total / 200000 * 8))} s (8 s per 200 000 messages measured locally)`);
} else if (!marker) {
  print('@MODE broken');
  print('Database');
  bad(`"chats" holds ${count('chats')} documents but there is no marker: the start refuses (restore the backup)`);
} else if (marker.done !== true) {
  print('@MODE partial');
  print('Database (migration started, not finished)');
  out(`marker: last finished step ${marker.step} of 12; the next start goes on from there`);
} else {
  print('@MODE after');
  print('Database (migrated)');
  const before = marker.before || {};
  out(`marker done; before: groups ${Number(before.groups)}, group members ${Number(before.groupMembers)}, messages ${Number(before.messages)}; orphans deleted ${Number(marker.orphans)}`);
  for (const c of ['groups', 'groupmembers']) if (count(c) > 0) bad(`old collection ${c} still holds ${count(c)} documents`);
  const chats = new Map();
  db.chats.find({}, {type: 1, deleted: 1}).forEach(c => chats.set(hx(c._id), c));
  const all = [...chats.values()];
  const groups = all.filter(c => c.type === 'GROUP'), directs = all.filter(c => c.type === 'DIRECT');
  out(`chats: GROUP ${groups.length} (${groups.filter(c => c.deleted === true).length} deleted), DIRECT ${directs.length}; member rows ${count('chatmembers')}`);
  const memberCount = new Map();
  db.chatmembers.aggregate([{$group: {_id: '$chatId', n: {$sum: 1}}}]).forEach(x => memberCount.set(hx(x._id), x.n));
  const wrongDirect = directs.filter(c => memberCount.get(hx(c._id)) !== 2).length;
  if (wrongDirect) bad(`${wrongDirect} DIRECT chats without exactly two members`);
  const emptyGroups = groups.filter(c => c.deleted !== true && !memberCount.get(hx(c._id))).length;
  if (emptyGroups) out(`live GROUP chats without members: ${emptyGroups} (already so before the migration)`);
  let total = 0, noChat = 0, unknownChat = 0, noCreated = 0, media = 0;
  db.messages.find({}, {chatId: 1, createdVersion: 1, msgType: 1, deleted: 1}).forEach(m => {
    total++;
    if (!m.chatId) noChat++; else if (!chats.has(hx(m.chatId))) unknownChat++;
    if (!(Number(m.createdVersion) > 0)) noCreated++;
    if (m.msgType === 'IMAGE' || m.msgType === 'AUDIO') { media++; print(`@M ${hx(m._id)} ${m.msgType} 0 ${m.deleted === true ? 1 : 0}`); }
  });
  out(`messages ${total} (${media} image/voice)`);
  if (noChat) bad(`${noChat} messages without chatId`);
  if (unknownChat) bad(`${unknownChat} messages whose chat does not exist`);
  if (noCreated) bad(`${noCreated} messages without createdVersion`);
  const dup = db.messages.aggregate([{$group: {_id: '$createdVersion', n: {$sum: 1}}}, {$match: {n: {$gt: 1}}}, {$count: 'n'}], {allowDiskUse: true}).toArray();
  if (dup.length) bad(`${dup[0].n} createdVersions used by more than one message`);
  const maxCreated = maxOf('createdVersion'), maxVersion = maxOf('version');
  out(`message counter ${counter}, highest createdVersion ${maxCreated}, highest version ${maxVersion}`);
  if (maxCreated > counter || maxVersion > counter) bad('a message is above the message counter: new messages would sort below it');
  const sysSender = count('messages', {msgType: 'SYSTEM', senderId: {$ne: null}});
  if (sysSender) bad(`${sysSender} SYSTEM messages still have a senderId`);
  const oldPins = count('users', {'settings.pinnedChats.group': {$exists: true}});
  if (oldPins) bad(`${oldPins} users still have old pins (group flag)`);
  const oldEvents = count('events', {$or: [{groupId: {$exists: true}}, {previousGroupId: {$exists: true}}]});
  if (oldEvents) bad(`${oldEvents} events still have groupId / previousGroupId`);
  const oldIdx = db.messages.getIndexes().map(i => i.name).filter(n => ['senderId_version_idx', 'receiverId_version_idx'].includes(n));
  if (oldIdx.length) bad(`old message indexes still there: ${oldIdx.join(', ')}`);
}
print(`@PROBLEMS ${problems}`);
EOF

echo "== Schneaggchat migration check (read-only)"
docker compose exec -T -e JS="$JS" "$DB_SERVICE" sh -c \
    'mongosh --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin db --eval "$JS"' \
    >"$TMP/db" 2>&1
if ! grep -q "^@PROBLEMS" "$TMP/db"; then
    echo "mongosh failed (service $DB_SERVICE running? run this in the folder with docker-compose.yml):"
    tail -n 5 "$TMP/db"
    exit 2
fi
grep -v "^@" "$TMP/db"
MODE=$(sed -n 's/^@MODE //p' "$TMP/db")
DB_PROBLEMS=$(sed -n 's/^@PROBLEMS //p' "$TMP/db")
grep "^@M " "$TMP/db" >"$TMP/msgs" || true

echo "Media files"
MEDIA_PROBLEMS=0
if docker compose exec -T "$APP_SERVICE" sh -c \
    'for d in images_messages audio_messages; do if [ -d /app/$d ]; then ls -1 /app/$d | sed "s|^|$d |"; else echo "$d -MISSING-"; fi; done' \
    >"$TMP/files" 2>/dev/null; then
    awk -v mode="$MODE" '
        FNR == NR { dir = ($3 == "IMAGE") ? "images_messages" : "audio_messages"; key = dir " " $2
                    orphan[$2] = $4; if ($5 == 0 && $4 == 0) want[key] = 1; next }
        $2 == "-MISSING-" { missing[$1] = 1; next }
        {
            d = $1; n = $2; files[d]++
            if (n ~ /^(group|user)_(image|audio)_[0-9a-f]+_message\./) {
                id = n; sub(/^(group|user)_(image|audio)_/, "", id); sub(/_message\..*$/, "", id); old[d " " id] = 1; nold[d]++
            } else if (n ~ /^[0-9a-f]+\./) { id = n; sub(/\..*$/, "", id); new[d " " id] = 1 }
            else { other[d]++; next }
            if (length(id) != 24) { other[d]++; next }
            has[d " " id] = 1
        }
        END {
            for (k in has) { split(k, p, " ")
                if ((k in old) && (k in new)) dup[p[1]]++
                if (orphan[p[2]] == 1) forphan[p[1]]++
                else if (!(p[2] in orphan)) stray[p[1]]++ }
            for (k in want) if (!(k in has)) { split(k, p, " "); nofile[p[1]]++ }
            split("images_messages audio_messages", dirs, " ")
            for (i = 1; i <= 2; i++) { d = dirs[i]
                if (d in missing) { printf "  %s: folder does not exist (the migration skips it)\n", d; continue }
                printf "  %s: %d files; old names %d, both names %d, of orphan messages %d, without a message %d, other names %d; image/voice messages without a file %d\n",
                    d, files[d], nold[d], dup[d], forphan[d], stray[d], other[d], nofile[d]
                if (mode == "after" && nold[d] > 0) { printf "  PROBLEM %s: %d files still have the old name\n", d, nold[d]; problems++ }
            }
            if (mode == "before") print "  old names get the new name <messageId>.<ext>; with both names the old one is deleted; files of orphan messages are deleted; the rest stays"
            exit problems
        }' "$TMP/msgs" "$TMP/files"
    MEDIA_PROBLEMS=$?
else
    echo "  not checked: service $APP_SERVICE is not running"
fi

PROBLEMS=$(( DB_PROBLEMS + MEDIA_PROBLEMS ))
case "$MODE" in
    before)  [[ $PROBLEMS -eq 0 ]] && echo "RESULT OK: the migration can run (back up the database and the media volumes first)" ;;
    after)   [[ $PROBLEMS -eq 0 ]] && echo "RESULT OK: migrated data looks right" ;;
    partial) echo "RESULT the migration has not finished: start the new server again, it goes on" ;;
esac
[[ $PROBLEMS -gt 0 ]] && echo "RESULT $PROBLEMS PROBLEM(S), see the lines above"
exit $(( PROBLEMS > 0 ))
