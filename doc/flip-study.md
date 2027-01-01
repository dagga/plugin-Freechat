# Study: FLIC and the FLIP protocol

Issue #43. Should Freechat reuse the code of FLIC, or talk to the users of FLIP?

**Conclusion:**

- **Do not reuse the code.** It has no license, and nobody has maintained it since 2013.
- **FLIP is still in use,** as the maintainer of Freechat confirmed on 2027-01-01. The number of its users is not known. So #43 stays open.
- **No bridge now.** A bridge that only reads is possible later, under the conditions of section 6.

This study comes from reading the sources of [FLIP](https://github.com/SeekingFor/FLIP) (commit `ad7f4a3`), [FLIC](https://github.com/SeekingFor/FLIC) (`2a3971e`) and [flircp](https://github.com/SeekingFor/flircp) (`939371e`). None of it was built or run, nothing was fetched from Freenet, and the authors were not contacted. The format below is described in our own words.

## 1. License and state

| | FLIP | FLIC | flircp |
|---|---|---|---|
| Language | C++ | Java plugin | Java plugin |
| License file for the project | none | none | none |
| License in the headers of its own files | none | none, except 3 files | none, except 3 files |
| Date of the last commit | 2013-02-04 (0.1.7) | 2013-03-18 | 2012-11-20 |

- **The 3 files** are the identicon classes (`Identicon`, `Bits`, `BitShiftedInputStream`), © David Roden, GPL version 3 or later.
- **FLIP bundles libraries** with their own licenses: PolarSSL (GPL version 2 or later), dlib (Boost), SQLite (public domain), librock (BSD style). This says nothing explicit about FLIP's own code.
- **Without a license, the code must not be copied.** This is a reading of the files, not legal advice.
- **FLIC would probably not compile** against the current fred: it uses `ObjectContainer` of db4o, which fred has removed. This was not tried.
- **A sign of later use:** an issue opened on flircp in April 2019 reports its messages in the log of the node.

## 2. Keys

The base name is `flip` by default, and the dates are in UTC. Every key changes each day.

| Content | Key | Who inserts |
|---|---|---|
| Announcement | `KSK@flip\|<YYYY-MM-DD>\|Announce\|<n>` | anybody, at the next free `n` |
| Identity | `USK@<user key>/flip\|<date>\|Identity/<n>` | the user, about every 10 min |
| Message | `SSK@<user key>/flip\|<date>\|Message-<n>` | the user, one counter per day for all types and channels |

- **Announcement:** only the text of the user's public SSK key, ending with `/`. FLIP inserts it at login, then every 6 h and at each new day.
- **Reading messages:** FLIP and FLIC subscribe to the USK form of the message key. FLIP also requests some later numbers itself (+1, +10, +25), to find missed messages.

## 3. Format

A file is made of lines `key=value`, then an empty line, then the body.

**Identity:** `name`, `rsapublickey`, `lastmessageindex`. No body.

**Messages:** all have `type` and `sentdate` (`YYYY-MM-DD HH:MM:SS`, UTC).

| `type` | Other fields | Body |
|---|---|---|
| `channelmessage` | `channel` | the text |
| `settopic` | `channel` | the topic |
| `privatemessage` | `recipient` (public key) | encrypted text |
| `joinchannel`, `partchannel` | `channel` | none |
| `keepalive` | `channels`, separated by spaces. flircp adds the topics of its channels as further fields, and FLIC reads them | none |

- A `keepalive` is sent after about 15 min without a message.
- `/me` is sent as in IRC, as a CTCP `ACTION` in the body.
- **Nicknames are not unique.** FLIP shows `nick_<number>`, with the number of the user in its local database. FLIC adds 2 to 4 characters of the key to a nickname which is already in use.

### Limits of size

| Content | Limit found in the code |
|---|---|
| Announcement | 512 bytes when reading |
| Identity | 1024 bytes when reading |
| Message | 32768 bytes when reading in FLIP. No explicit limit found when sending |
| Message with topics (flircp) | topics are left out beyond 1024 characters |
| Nickname in FLIP | 1 to 15 characters |
| Channel | no length limit found. No NUL, BEL, CR, LF, space, comma or colon |

- **One SSK block holds 1024 bytes.** The headers of a `channelmessage` take 59 bytes and the name of the channel, which leaves about 950 bytes for the text. A longer file needs at least one more block, and so more time.
- FLIP inserts its messages with `RealTimeFlag=true` and no extra insert (`ExtraInsertsSingleBlock=0`). fred's default, which Freechat keeps, is 2.

### Private messages

RSA with 1024 bits and PKCS#1 v1.5 padding, in blocks of at most 117 bytes, each in Base64. This is too weak today. FLIC does not support them.

## 4. The first findings of the issue, checked

| Finding | Result |
|---|---|
| Own identities, one SSK pair and one RSA key per user | confirmed |
| No trust system | confirmed. FLIP has an `Ignored` flag in its local database, but no code was found that sets it to true |
| Discovery by the next free `KSK` | confirmed |
| One key per user, day and message | confirmed |
| Rooms are in the content, so all the messages of a user are fetched | confirmed |
| `RealTimeFlag=true` | **partly.** FLIP sets it for messages only: its announcements and identities are bulk. FLIC sets it for all its fetches |
| RSA 1024 and PKCS#1 v1.5; not in FLIC | confirmed |
| History of FLIC only in memory | confirmed |
| No license file | confirmed, see section 1 for the headers |

## 5. What a bridge would cost

- **Spam.** Anybody can insert announcements, at no cost, and can also fill the numbers of a day. A reader has to limit the announcements per day, the users it follows and the messages per user.
- **Load.** Each user followed costs one series of requests, whatever the rooms of interest. The announcements of the day cost some more. #6 gives the cost of such series.
- **Losses.** A message has its own key and is not repeated, so a lost block is a lost message. A Freechat edition repeats the last messages.
- **Anonymity.** A second identity that publishes at the same times as the WoT identity links the two. Even a bridge that only reads shows on the network that the node requests the keys of FLIP.
- **Code.** A second format, a second list of members without Score, and a second key schedule, to maintain and to test.

**Ideas worth keeping, without the code:** a short piece of the key after an ambiguous nickname, and the modes of FLIC for a client which only reads ("ghost") or which writes without showing its presence ("stalker").

## 6. Recommendation

FLIP is in use, so #43 is not closed for lack of users. What remains to decide is whether a bridge is worth its cost.

1. **Only a few users: no bridge.** It is simpler to tell them about Freechat. The proposed limit is 5 different users over two weeks. The count of section 7 can tell, if the maintainer does not know.
2. **More users: a bridge that only reads,** and only if all of this holds:
   - the first version of Freechat works (#7, #15);
   - it is written from this description, without any code of the three projects;
   - it is off by default, its messages are marked as not verified, and their number is limited;
   - it does not support private messages.
3. **Writing** is a separate decision, after #4, with an identity created on purpose for it.

## 7. Still open

**The count.** Optional: it is no longer needed to know whether FLIP is in use, only to know by how many. Not done: it contacts a real node, so it needs the user's approval. The tool of [measurements.md](measurements.md) does it. It never inserts, and it does not write the keys it finds. Without the last option, it only prints the plan:

```
./gradlew measureTool
java -cp 'build/measure/*' freechat.measure.Main flip-count --node=HOST:PORT \
  --past-days=14 --out=../freechat-results/flip-past --yes-fetch-from-the-real-network
```

| | Options | Requests planned, if nothing is found |
|---|---|---|
| Past 14 days, once | `--past-days=14` | about 42 |
| Next 14 days, every hour | `--past-days=0 --days=14` | about 1092 |

- **Start with the past days.** They already give a lower limit for the number of users.
- **An empty result for past days proves little:** old blocks which nobody requests may have fallen out of the network. The two weeks from now on give a better number.
- **A user counts as one key.** One person can have several, and a flood of keys is not a crowd.

**The authors.** Not contacted. This is only needed to reuse code, which this study advises against.

**The latency of FLIP messages.** Not measured. "One key per message" against "repeat the last messages" only matters if a bridge is built, so it can wait for the count.
