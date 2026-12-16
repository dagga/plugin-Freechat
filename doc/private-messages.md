# Freechat private messages

**Status: design draft for #9.** Nothing implements it, and nothing in it is decided yet. Section 12 lists the decisions to take, with a recommendation for each.

The figures marked *initial* are first guesses, like those of `doc/protocol.md`. The load measurement (#6) and a test of the design on the real network would confirm or change them.

This document extends `doc/protocol.md`, called "the protocol" below. It uses its terms: member, room, edition, active identity, presence, startup delay, switch of identity.

## 1. Overview

- A **private message** goes from one member to one other member. Nobody else can read it, and nobody else can tell that the two members talk.
- Each member who accepts private messages publishes a **PM key**, an X25519 public key, as a property of its WoT identity (section 4.1).
- Two members compute the same **pair secret** from their PM keys, without exchanging anything (section 4.2).
- From the pair secret, each member derives a sequence of secret **slots** for each direction of the pair. A slot is a single SSK block, inserted under a KSK whose keyword only the pair knows (section 4.3). It holds one **block** of up to 1024 bytes, encrypted again with keys that change at each round trip, for forward secrecy (section 6).
- The recipient requests the next slot of each of its contacts, at a rate that depends on how recently they talked (section 7.2).
- A first contact is announced by a **knock**: a field of the sender's room editions, random to everyone but the recipient (section 5).
- The recipient's node acknowledges what it received. The sender repeats what is not acknowledged (section 7.3).

There is no handshake, no public inbox and no server. As for rooms, there is no history on the network.

## 2. Prior art

From memory, not checked against their sources:

- **Freemail** (mail over WoT identities) has, in outline:
  - a *mailsite* per identity, with an RSA public key and the keyword of a public KSK inbox;
  - a **RTS** (request to send), inserted to the recipient's inbox at a KSK made of that keyword, the date and a counter, encrypted to the recipient's RSA key, which carries the secrets of a new channel;
  - a CTS (clear to send) back, then messages in **slots** of the channel: each slot is a hash of the previous one, and the recipient polls a few slots ahead;
  - acknowledgements in keys derived from each message.

  What to keep: secret per-pair slots, which observers cannot link to the pair. What to avoid:
  - the public inbox: anyone can insert into a KSK, so it can be flooded or squatted, and everyone sees when an identity receives a new contact;
  - a round trip before the first message, and a delay of minutes to hours, which a chat cannot afford.
- **Frost** posts encrypted messages on its public boards. Everyone downloads them, and the name of the recipient is shown in the clear. The common board protects the content but not who talks to whom.
- **FMS** and **Sone** have no private messages, as far as is known: their users turn to Freemail.
- **FLIP**, the IRC proxy of the FMS ecosystem, was not checked.
- **Freetalk** has no private messages.

## 3. Threat model

### 3.1 Who may learn what

| Who | Learns | Does not learn |
|---|---|---|
| **The network:** nodes on the path of the inserts and requests | that a node inserts or requests SSK blocks, all of the same size | the content, the pair, that the blocks are private messages at all |
| **An attacker with many nodes**, tracing the source of inserts and requests (protocol, section 7.3) | which node inserts a key, or requests it, given enough samples | the content |
| **Third parties watching the WoT** | which identities accept private messages (their PM key) | who talks to whom, when, how much |
| **Other members of a room** | the room editions of each member, as today; the `Knock` field looks random to them | that a knock happened, or for whom |
| **The other party** | the messages, their times rounded to the minute, when its own messages reached the sender's node (the acknowledgements), the sender's current ratchet keys | the node of the sender, unless it traces it like any attacker (section 3.4) |
| **Someone who steals a PM private key later** | where the slots of the owner's channels are, how many blocks were exchanged and when, for the blocks still on the network | the content of the blocks protected by the ratchet (section 6.2) |

### 3.2 Content

- **Confidentiality:** only the two members can read a message. The block is encrypted twice: by fred, with the key of the KSK, which only the pair knows, and by Freechat, with a key of the ratchet.
- **Integrity and authenticity:** a block that decrypts comes from one of the two members, since the keys derive from the pair secret. Each direction has its own slots and keys, so a member never takes its own blocks for the other's.
- **Replay and reordering:** the slot index and the identities are bound into each block (section 6.1), and messages are numbered (section 7.4).

### 3.3 Metadata

- **Who talks to whom:** hidden from everyone but the pair. The slots of a pair are KSKs with random-looking keywords. The PM keys are public but say nothing about pairs. There is no inbox and no handshake on a public key.
- **When:** the other party sees the time of each message, rounded to the minute, and the time the blocks arrive. Nobody else can tell when the pair talks.
- **How much:** every block has the same size, 1024 bytes. The number of blocks is visible only to the pair, and to whoever steals a PM private key (section 3.1).

### 3.4 Linkability to the node

- **Inserts:** a block is inserted from the sender's node, like a room edition. The limit of the protocol, section 7.3, applies: an attacker near the node can trace the source.
- **Requests: a new handle for the other party.** A room edition is requested by every reader of the room, but a slot of the pair is requested only by the recipient's node. The other party, who knows the keys, can watch for these requests with its own nodes, and each request is a sample for tracing the recipient's node. A member who accepts first contacts without a shared room (section 5.2) gives this handle to every identity it polls.

  This is no worse than what rooms already give: anyone can predict the next edition of a member in a room, and watch for its insert every 10 min, for as long as the node runs. The user must still be told: talking privately with someone lets them try to locate your node.
- **Room activity:** a private message adds nothing to the room editions but the `Knock` field, which is always there and random to all but the recipient (section 5.1).

### 3.5 Deniability

- **Content:** blocks are not signed by the WoT identity. The keys derive from a secret that both members hold, so the recipient could have written any block itself, and cannot prove to a third party who wrote it.
- **Contact:** a knock sits in the sender's room edition, which the sender's identity signs. A recipient who reveals its own PM private key lets a third party check that the knock was meant for it, and so prove that the sender tried to contact it at that time, but not what it said. Revealing that key also exposes all the recipient's other conversations, which makes it costly. This is a limit of the design.
- **WoT:** the PM key is signed with the identity, which only proves that the identity accepts private messages.

### 3.6 Out of scope

- A compromised node: its owner, or whoever controls it, reads everything, past messages included while they are kept (section 7.6).
- Traffic analysis of the whole network, beyond source tracing.
- Content that identifies the person, such as a time zone given in a message.

## 4. Keys and addressing

### 4.1 The PM key

Each own identity that accepts private messages has an X25519 key pair, its **PM key**.

- **Derivation:** the private key MUST be derived from the identity's insert URI, so that it survives the loss of Freechat's directory and needs no backup:

  ```
  ikm     = routing key || crypto key of the identity's insert URI (the raw bytes)
  private = HKDF-SHA256(salt = "Freechat PM key", ikm, info = "X25519 " || generation, 32 bytes)
  ```

  `generation` is a decimal number, 0 at first. It grows by 1 when the user replaces the key, for example after a suspected leak.
- **Publication:** the public key MUST be published as a property of the WoT identity:

  ```
  Freechat.PMKey = x25519:<generation>:<public key in Base64 URL-safe, without padding>
  ```

  WoT accepts this name: Latin letters, digits and periods. It inserts the property with the identity, signed by the identity's key, and every WoT node fetches it with the identity.
- **Opt-in:** Freechat sets the property only when the user asks to accept private messages for that identity, and only while it is the active identity (section 9). Setting a property is a public change of the identity, as adding the context `Freechat` is.
- **Replacement:** a new generation is published in the same property. The node keeps the private keys of the older generations for **60 days** (*initial*): the other nodes see the change only when their WoT fetches the new identity file, which may take hours. Channels created earlier keep their pair secret (section 4.2).
- **Withdrawal:** removing the property stops new first contacts once the other nodes see it. The node also stops reading and acknowledging the channels of the identity.

**Why a WoT property** rather than a document of its own under the identity's SSK: every WoT node already fetches the identity file of every identity it knows. A node which needs a PM key therefore makes no request for it. A request for the PM key of B, made only when someone wants to contact B, would tell the nodes on its path that someone is about to contact B.

### 4.2 The pair secret

Two members A and B compute:

```
ss     = X25519(own PM private key, other's PM public key)
ids    = the two identity IDs, in ASCII byte order, joined by a line feed
K_pair = HKDF-SHA256(salt = "Freechat PM 1", ikm = ss, info = "pair\n" || ids, 32 bytes)
K_slot = HKDF-Expand(K_pair, "slot", 32)
K_knock = HKDF-Expand(K_pair, "knock", 32)
```

- A node MUST refuse a PM key whose `ss` is all zeros: a low-order point.
- The node stores `K_pair` with the channel when it creates it. A later change of either PM key does not move an existing channel.
- Two own identities of the same node never form a pair (section 9).

### 4.3 Channels and slots

A **channel** is the pair seen from one own identity. It has two directions, one per sender. Each direction has slots numbered from 0. Slot *n* of the direction whose sender has the ID *S* is:

```
keyword(S, n) = "freechat-pm-" || hex(HMAC-SHA256(K_slot, S || "\n" || n in decimal))
slot(S, n)    = KSK@<keyword(S, n)>
```

- **Why a KSK:** fred derives the signing key and the encryption key of a KSK from its keyword alone (`ClientKSK.create`). With a secret keyword of 256 bits, a KSK is an SSK which only the pair can insert, find or read. Each slot has a key of its own, so nobody can link two slots, or a slot to the pair.
- **One block per slot:** a slot holds one block, inserted once. A block MUST NOT be composed twice for the same slot: a retry of the same slot sends the same bytes, and anything new goes into the next slot (section 6.1 says why).
- **Collision:** if fred reports that the slot already holds other data, the sender moves to the next slot. Only someone who knows the pair secret can cause this.
- **Counters:** the sender stores the next slot to use, and the recipient the next slot it expects. They never go back. A sender which lost its counters, for example after the loss of Freechat's directory, requests its own slots from 0 until it finds a free one, as for the editions of rooms (`StateStore.raiseCounters`).

### 4.4 Why per-pair slots

| | **Per-pair slots (proposed)** | Encrypted to the recipient, on a common board | Freemail's RTS and CTS |
|---|---|---|---|
| Where the message goes | a secret KSK of the pair | the sender's own USK, or a public KSK board | a public KSK inbox of the recipient for the RTS, then secret slots |
| Who talks to whom | hidden | own USK: hidden, but everyone sees when and how much each sender sends; Frost-style board: the recipient is often shown | everyone sees when the recipient gets a new contact |
| Recipient's polling | one slot per contact | every possible sender, all the time, and a trial decryption of every message | its inbox, then one slot per contact |
| First contact | a knock in a shared room (section 5.1), or slow polling | immediate, at a high cost of polling | one round trip, minutes to hours |
| Spam and flooding | only accepted identities are read | public KSK board: anyone can flood it | anyone can flood or squat the inbox |
| Deniability | yes, except the knock (section 3.5) | depends on signatures | RTS signed by the sender |

The common board only works if the recipient follows every possible sender at the rate of a conversation, which costs far more than a room. Freemail's inbox leaks first contacts and invites flooding. Per-pair slots leak nothing to third parties. Their only problem is the first contact, which section 5 solves.

## 5. First contact

The recipient does not know who will write to it. It cannot request the slots of every accepted identity at the rate of a conversation. Two means let it learn of a new message.

### 5.1 The knock

A new key of the room editions, `Knock`, tells one member present in the room that the author wants to talk.

- **Value:** 16 bytes, in Base64 URL-safe without padding: 22 characters.
- **Always there:** every room edition of an identity that has a PM key MUST hold a `Knock`. When the author has no knock to make, the value is random. Readers cannot tell a knock from a random value.
- **Knock for B,** in the edition *e* of A in the room *r*:

  ```
  Knock = the first 16 bytes of HMAC-SHA256(K_knock, "knock\n" || r || "\n" || e in decimal)
  ```

- **Check:** for each edition of a member A that it reads, the node of B computes the knock A would make for B, and compares it with the field. This costs one HMAC per edition, with `K_pair` kept for each member.
- **What a knock does:** if B accepts first contacts from A (section 8), B's node puts the channel with A in the *active* state (section 7.2). It then finds A's first block within about 20 s.
- **When A knocks:**
  - A wants to send to B, and B's node may be polling the channel slowly: no message was exchanged in the last 7 days, in the view of A's node (section 7.2);
  - and B is present in a room where A is.
- **Which editions:** A puts the knock in its next editions in that room, whatever their kind, until a block of B arrives, at most 3 editions or 30 min. With several knocks to make, A takes them in turn, one per edition.
- **No edition of its own:** a knock waits for the next edition A publishes in the room: a message, a follow-up, or a presence edition, at most 10 min later. An edition inserted only to carry a knock, out of A's usual rhythm, would tell the room that A did something private at that moment. Section 12, question 7, discusses this.
- **Unknown keys:** a reader which does not know private messages ignores `Knock`, as the protocol says of unknown keys (section 4.1). Its 29 bytes leave less room for repeated messages and `Seen` entries. In the filling order of section 4.1 of the protocol, `Knock` belongs to the fields that are always there.

### 5.2 Polling first slots

Without a shared room, a knock is impossible. The node of B may then request slot 0 of the direction from A to B, for every identity A it would accept a first contact from (section 8), at a slow rate: **60 min ± 6 min** (*initial*), as for the members of section 6.1 of the protocol who are not known in a room. A first message then arrives after 30 min on average, and up to about an hour.

## 6. Encryption

### 6.1 Format of a block

A block is exactly **1024 bytes**: it fills one SSK block, and every block has the same size.

| Offset | Bytes | Content |
|---|---|---|
| 0 | 1 | Format version: `1`. |
| 1 | 32 | The sender's current ratchet public key (section 6.2). |
| 33 | 8 | The ID of the recipient's key that the sender used: the first 8 bytes of the SHA-256 of that public key. |
| 41 | 967 | The encrypted payload. |
| 1008 | 16 | The GCM tag. |

**Payload:** 2 bytes of length *L*, big-endian, then *L* bytes of text, then zero bytes up to 967 bytes. The text has the encoding of section 4.1 of the protocol, at most **965 bytes**.

**Keys of a block** sent by *S* in slot *n*:

```
dh    = X25519(S's ratchet private key, the recipient's key used)
okm   = HKDF-SHA256(salt = K_pair, ikm = dh,
                    info = "block\n" || S || "\n" || n in decimal || bytes 0 to 40 of the block, 44 bytes)
key   = okm[0..32]    AES-256
nonce = okm[32..44]   GCM nonce
AAD   = bytes 0 to 40 of the block || the two identity IDs, as in section 4.2 || n in decimal
```

- **Cipher:** AES-256-GCM. The key is used once, for one slot. Encrypting two different payloads with the same key and nonce would break GCM: this is why a slot is never composed twice (section 4.3).
- **Authentication:** the salt `K_pair` comes from the PM keys of both members, so only they can compute the key.
- **Validation:** a node drops a block, and logs it, if it is not 1024 bytes, has another version, names a recipient's key the node does not hold, fails the tag, or holds a payload that breaks section 6.3. A dropped block still counts as read: the node goes on with the next slot.

### 6.2 Ratchet and forward secrecy

The keys of a block depend on a Diffie-Hellman between ratchet keys, which both members delete after use. Someone who later steals a PM private key cannot decrypt the blocks whose ratchet keys are gone.

- **Own ratchet key:** each member has, for each channel, a current ratchet key pair, generated at random. Its public key is in the header of every block it sends.
- **Recipient's key used:** the latest ratchet public key of the other member that the sender has read in a valid block, or the other member's PM key if it has read none yet.
- **Step:** when a member reads a valid block of the other member that used its *current* ratchet key, it generates a new current ratchet key for its next blocks. There is one step per round trip, as in Signal's Double Ratchet.
- **Deletion:** a member keeps its older ratchet private keys until the other member's blocks have moved on to a newer one, and every earlier slot has been read or abandoned. It MUST then delete them. It MUST delete any ratchet private key 30 days (*initial*) after it was replaced, in any case.
- **First blocks:** before the recipient has answered, the sender uses the recipient's PM key. These blocks are protected against a later theft of the sender's keys, but not against a theft of the recipient's PM private key. This is the case of every protocol without a round trip, such as X3DH without one-time prekeys.
- **Recovery:** after a theft of the ratchet state, the next round trip gives new keys that the thief cannot compute without the PM private key.

**What forward secrecy does not cover:**

- The slot keywords derive from `K_pair`, so a thief of a PM private key can find the blocks still on the network, and their number and times, but not their content (section 3.1). Ratcheting the slot keywords too would force the recipient to request several possible slots for each contact.
- The data on disk: a deleted key may stay in the file system, and messages kept on disk (section 7.6) are not protected.

### 6.3 Fields of the payload

| Key | Presence | Value |
|---|---|---|
| `Version` | always | `1`. |
| `Time` | always | Time of the composition of the block, in seconds UTC, rounded down to the minute. |
| `Ack` | optional | The highest message number *N* such that every message of the other member up to *N* was received. Absent if none was. |
| `Message.<i>.Number` | per message | As in section 4.2 of the protocol: numbered from 0 per direction, growing by 1, never going back. |
| `Message.<i>.Time` | per message | When the member sent it, rounded down to the minute. |
| `Message.<i>.Text` | per message | Section 4.4 of the protocol: at most 400 bytes. |
| `Message.<i>.Action` | optional | `true` for `/me`, or `false`. |

There is no `Room`, `Presence`, `Topic` or `Seen`. Unknown keys are ignored.

### 6.4 Size

With 965 bytes of text, a block always holds one message of 400 bytes with its fields, and the `Ack`. Two messages of 400 bytes fit only with short numbers and no `Action`: about 463 bytes each, plus about 40 for `Version`, `Time`, `Ack` and `End`. Usual chat lines are much shorter, and several fit. A longer line is split into several messages, as in rooms.

### 6.5 Primitives available to a plugin

Freechat runs on Java 8, like Hyphanet, so it cannot rely on the X25519 of the JDK, which came with Java 11. What fred ships is enough:

| Need | Source |
|---|---|
| X25519 | `org.bouncycastle.math.ec.rfc7748.X25519`, in the `bcprov-jdk15on-1.59` that fred puts on the node's class path |
| HKDF | `org.bouncycastle.crypto.generators.HKDFBytesGenerator` (same jar) |
| AES-256-GCM, HMAC-SHA256, SHA-256 | the JDK (`AES/GCM/NoPadding`, `HmacSHA256`), or `GCMBlockCipher` of Bouncy Castle; fred's `freenet.crypt.SHA256` and `HMAC` |
| Random numbers | the node's `RandomSource`, or `SecureRandom` |
| KSK insert and request | `HighLevelSimpleClient`, as for the editions, with a `KSK@` URI |

The `rfc7748` classes are a low-level API, which later versions of Bouncy Castle still have. Should they go away, `freenet.crypt.ECDH` on P-256 is a fallback, with public keys of 33 bytes compressed instead of 32: the header would grow by one byte. There is no signature, hence no need for Ed25519, which Bouncy Castle 1.59 lacks.

## 7. Delivery

### 7.1 Sending

Like the room editions, all blocks are inserted with `RealTimeFlag=true`, from the active identity only (section 9).

| Event | Block inserted, in the next slot |
|---|---|
| The user sends one or more messages to the contact | One block, **2 to 8 s** after the first, at random, with every message sent to that contact during the delay, then the unacknowledged ones as space allows. |
| **Follow-up:** 20 to 30 s after a block with new messages, if no other block followed and no `Ack` covers them yet | One block repeating the unacknowledged messages. As in rooms, it catches a lost ULPR offer: a request for a slot that just failed may be refused for 5 min by the nodes on its path, but the next slot is a new key. |
| **Acknowledgement:** messages were received, and no block went to the contact since | One block with `Ack` and no message, **30 to 90 s** (*initial*) after the reception, at random. A block with messages sent meanwhile carries the `Ack` instead. A block with no message is never acknowledged. |
| **Retry:** messages are still unacknowledged 5 min, then 30 min, after the last block that held them | One block repeating them. |
| **Sign of life:** messages are still unacknowledged after the retries, and the contact shows it runs: a valid block of it, or a room edition with `Presence=here` | One block repeating them, at most once per 6 hours. |

- **Repetition:** the unacknowledged messages are repeated oldest first, since the oldest one holds back the cumulative `Ack`. New messages come before repeated ones, oldest first, as in rooms.
- **Failure:** a message unacknowledged **7 days** (*initial*) after it was sent is shown as not delivered, and no longer repeated.
- **Failed inserts:** a block whose insert failed for a transient reason is inserted again in the same slot, with the same bytes. A block whose slot is taken goes, composed again, into the next slot.

### 7.2 Polling

The recipient requests the next slot it expects of each contact itself, like the editions of present members, and does not rely on fred's polling. The rate depends on the state of the channel, which the node computes from the time of the last message exchanged in either direction:

| State | When | Requests |
|---|---|---|
| **Active** | a message exchanged in the last 5 min, or a knock of the contact in the last 10 min | slot *n* and slot *n* + 1, every **20 to 30 s**, at random |
| **Recent** | a message exchanged in the last 7 days | slot *n* every **10 min** ± 1 min, which keeps the ULPR entries alive (about 14 min); slot *n* + 1 every third time |
| **Dormant** | a channel exists, with no message for 7 days | slot *n* every **60 min** ± 6 min, *n* + 1 every third time; a knock wakes it up |
| **Stranger** | an identity that could contact the user (section 8), with no channel yet | slot 0 every **60 min** ± 6 min (section 5.2), if the user allows first contacts without a shared room |

- **Catching up:** when a request finds a block, the node requests the next slot at once.
- **Lost slots:** when slot *n* + 1 is found while *n* was not, the node reads *n* + 1, requests *n* once more, then abandons it. The messages of a lost block are repeated in later blocks, so nothing is lost.
- **The user's screen plays no part:** the rates depend only on the messages exchanged, not on whether an IRC client is connected or a conversation is open (section 9).

**Cost of polling,** per minute, with *a* active, *r* recent, *d* dormant contacts and *s* strangers polled:

```
about 4.8·a + 0.13·r + 0.02·d + 0.017·s requests
```

For example, 2 active, 15 recent, 40 dormant and 200 strangers give about 16 requests per minute. Reading a room with 30 active members present costs about 70. The strangers dominate the idle cost, and make one X25519 each, once.

### 7.3 Acknowledgements

- `Ack` is cumulative, on message numbers, not slots.
- It means that the node received the messages, not that the person read them. Freechat MUST NOT publish read receipts or typing notifications: they would tell when the person is at the screen, which section 7.1 of the protocol hides.
- The sender shows a message as *delivered* once an `Ack` covers it.

### 7.4 Order and duplicates

- A node drops a message whose number it has already received from that contact.
- Messages are shown by their `Time`, then by number, the two directions merged.
- A gap in the numbers is not waited for: later messages are shown at once, and the missing ones arrive repeated.

### 7.5 Times

- Times are rounded down to the minute, as in the protocol, section 7.1.
- Unlike rooms, a message older than 25 min is still shown: a recipient whose node was off reads it later, with its own time, marked as late.
- A `Time` in the future is treated as the time of reception, as in rooms.

### 7.6 Offline delivery

- **Recipient's node off:** the blocks wait on the network. When the node starts, it reads its channels at once, from the slot it expects. Its acknowledgements wait for the end of the delay at startup (section 9). Blocks that dropped out of the network meanwhile are recovered by the retries on a sign of life (section 7.1).
- **Sender's node off:** its unacknowledged messages are kept on disk, with the channel, and repeated after the restart, after the delay at startup.
- **Messages received while no interface is connected** are kept, and shown when one connects, as in rooms. Since the sender sees them as delivered, the node SHOULD keep the unread ones on disk until they are shown, at most 30 days (section 12, question 8).

## 8. Spam and abuse

- **First contact:** B's node acts on a knock of A, or polls A as a stranger, only if A has a PM key, A is not ignored, and A's Score in the view of B's active identity is at least a threshold:
  - **knock in a shared room:** Score of 0 or more, as for reading the room: whoever can talk to you in a room can write to you privately;
  - **stranger polling:** Score above 0 (*initial*): someone the user's web of trust actually trusts. A newcomer who only solved CAPTCHAs has a Score of 0.
- **Existing channel:** a contact whose Score falls below 0 is no longer read, as in rooms. Its blocks are not acknowledged.
- **Ignore list:** the local ignore list of the protocol, section 2, covers private messages. The node stops reading the channel, checking knocks and acknowledging. It publishes nothing: the sender cannot tell an ignore from an offline recipient, except that the recipient keeps appearing in rooms.
- **Rate limits on reception** (*initial*):
  - at most 5 knocks acted on per hour; the next ones are ignored for that hour, and the user is told;
  - a contact that fills more than 30 slots in 10 min goes back to the *recent* rate for an hour, and the user is told.
- **Rate limits on sending** (*initial*): at most 10 new channels per hour and identity, and at most one block per 5 s per channel, follow-ups and retries included.
- **Trust:** Freechat never changes a trust value without an explicit request of the user, since a WoT trust is public. The user may give a negative trust to a spammer, which the interface offers with that warning.

## 9. Interaction with the anonymity rules

**One active identity (protocol, section 7.2).**

- Only the active identity inserts blocks, of every kind: messages, follow-ups, acknowledgements, retries. Only its room editions carry knocks.
- The channels of the other own identities are not read. Their contacts' messages wait on the network, and in the contacts' retries, until the identity is active again.
- A PM key is set or removed only while the identity is active: a WoT insert of the identity is a public event.
- Two own identities of a node never talk to each other: Freechat refuses it. Each own identity has its own PM key, derived from its own insert URI, and its own channels. Nothing in a block reflects the node rather than the identity.

**Switching to another identity.**

- When the switch starts, the old identity stops at once: no block, no request of its slots, no acknowledgement. Its queued messages fail, and the user is told (section 12, question 9).
- The new identity's channels are read at once, like the rooms with its view. Its blocks wait until the switch completes, then the delays of section 7.1 apply.

**Delay at startup (protocol, section 7.1).** Reading the channels starts at once. Inserting waits for the end of the same delay of 0 to 5 min as the rooms: acknowledgements sent the second the node starts would tell the contacts when it restarted.

**Insert delay, batching, rounded times.** A block waits 2 to 8 s after the first message, and holds every message sent to that contact meanwhile. Acknowledgements wait 30 to 90 s, whether or not the user is at the screen. All times are rounded down to the minute.

**Can a private message link two identities of the same node?**

- **Not by its keys or content:** they are separate per identity, as said above.
- **By timing, as rooms already do:** a contact who writes to two identities of the same node sees one stop acknowledging when the other starts, 25 to 30 min later. This is the limit "Switches of identity" of the protocol, section 7.3.
- **By requests:** a contact of both identities, with nodes of its own, can try to trace the requests of each, and find the same node (section 3.4). This is the limit "Source tracing" of the protocol, section 7.3.
- **By the user:** the person may write the same way, or tell the same things, to both. No protocol can prevent it.

**Limits to add to the protocol, section 7.3, and to the welcome message of the IRC server:**

- a private conversation lets the other party look for your node, through your requests of its slots;
- a knock can be proved to be meant for its recipient, if the recipient gives up its PM private key;
- a theft of a PM private key reveals when and how much the owner talked with each contact, for the blocks still on the network, but not the content protected by the ratchet.

## 10. User interface

### 10.1 IRC

| Command | Today | With private messages |
|---|---|---|
| `PRIVMSG nick :text` | `531`: "Private messages are not supported yet" | Queued for the member. The client opens a query window as for any IRC server, and `echo-message` shows the message at once. |
| `PRIVMSG nick :\x01ACTION text\x01` | `531` | An action, `Action=true`. |
| any other CTCP to a nick (`VERSION`, `PING`, `TIME`, DCC) | refused | Never published: dropped with a NOTICE, as in rooms. |
| `NOTICE nick :text` | ignored | Still ignored, never published: clients send NOTICEs on their own. |
| `WHOIS nick` | identity, Score, trust | Adds a line: accepts private messages or not. |

- **Refusals:** `401` if the nick names no member. `531` with the reason otherwise: the member has no PM key; the active identity does not accept private messages; a switch of identity is in progress; the target is an own identity; the member is ignored.
- **Reception:** `:nick|LXR1!… PRIVMSG <own nick> :text`, with the `server-time` tag set to the message `Time`. The nick of a member who is in no shared room is built like any other.
- **Status:** IRC has no delivery receipt. The server sends a NOTICE in the query window only when it matters: not delivered after 30 min ("the member may be offline"), and failed after 7 days. Messages sent during the delay at startup are not refused: they wait for its end, as in rooms.

### 10.2 Web interface

- `/msg nick text`, typed in a room, sends a private message, and shows a notice in the room with a link to the conversation. It is no longer refused.
- `/query nick` opens the conversation page; `/query nick text` also sends `text`.
- **Conversation page:** like a room page, with a mark on each own message: waiting (delay at startup, insert delay), published, delivered, not delivered yet, failed.
- **Room list:** the conversations, with their unread messages.
- **Identity page:** "Accept private messages" for the active identity, with a warning that it publishes a WoT property, that the change takes time to reach the other nodes, and the limits of section 9. It also offers to replace the PM key.
- **Member names** in rooms offer a link to a private conversation, when the member has a PM key.

## 11. Costs

- **Per message burst:** one block, plus a follow-up, plus an acknowledgement from the other side unless it answers. That is 2 to 3 SSK inserts per burst, against 2 for a room message.
- **Polling:** section 7.2. The *recent* contacts cost one request per 10 min each, and the strangers one per hour each.
- **Knocks:** 29 bytes in every room edition of a member with a PM key, and one HMAC per edition read.
- **Computing:** one X25519 per pair, kept with the channel or in memory for the members read, and one per block for the ratchet.
- **Storage:** per channel, about 200 bytes of state, plus the unacknowledged and unread messages.

## 12. Open questions

Each question lists the options, and the recommendation first.

1. **Addressing.**
   - **Per-pair KSK slots from a static Diffie-Hellman, with knocks (recommended):** nothing leaks to third parties, and a first contact is fast in a shared room.
   - Freemail's RTS and CTS: a public inbox that leaks first contacts and can be flooded, and slow.
   - A common board encrypted to the recipient: either costly polling of every sender, or visible pairs.
2. **Where the PM key is published.**
   - **A WoT property (recommended):** no request reveals who is about to contact whom, and the key comes signed with the identity.
   - A document under the identity's SSK: it changes faster than WoT, but the request for B's key tells the nodes on its path that someone is about to contact B.
3. **Origin of the PM private key.**
   - **Derived from the identity's insert URI, with a generation (recommended):** no backup, and it survives the loss of Freechat's directory. Whoever has the insert URI can already impersonate the identity.
   - Random, stored by Freechat: independent of the insert URI, but lost with the directory, which breaks every channel.
4. **Forward secrecy in the first version.**
   - **Yes, with the ratchet of section 6.2 (recommended):** 40 bytes per block, and a change of format later would need both sides to upgrade.
   - No: static keys only, simpler, but every message is exposed to a later theft of a PM private key.
5. **First contact without a shared room.**
   - **Polling the strangers with a Score above 0 every 60 min, on by default (recommended):** a first message arrives within about an hour, at about one request per minute for 60 strangers. The handle it gives for tracing the node (section 3.4) is the one rooms already give.
   - Off by default: no cost, but members who share no room cannot talk.
   - Only the identities the user trusts directly: cheap and safe, but few people do that.
6. **Threshold for a knock.**
   - **A Score of 0 or more, as for the room (recommended).**
   - Above 0: fewer unwanted contacts, but newcomers cannot write until someone trusts them.
7. **Latency of a knock.**
   - **Wait for the next edition in the room, at most 10 min (recommended):** nothing shows. The first message takes a few minutes, then the conversation runs at room speed.
   - Insert an edition at once: about 30 s, but the room sees an edition out of the member's rhythm, which tells that it did something private at that moment.
8. **Received messages on disk.**
   - **The unread ones only, until shown, at most 30 days (recommended):** an acknowledged message is never lost by a restart.
   - Memory only, as rooms: a restart loses unread messages that the sender sees as delivered.
   - Full history on disk: convenient, but a seized disk reveals the conversations.
9. **Queued messages at a switch of identity.**
   - **They fail, and the user is told (recommended):** nothing is published long after the user asked.
   - They wait until the identity is active again.
10. **Delivery horizon.**
    - **7 days (recommended):** after that, the blocks have probably left the network.
    - Longer: more retries, more load, for little.
11. **Opt-in.**
    - **Off by default, per identity, enabled by the user (recommended):** publishing the property is a public change of the identity.
    - On with the context `Freechat`: simpler, but it changes the identity without an explicit request.
12. **The `Knock` key in the room editions.**
    - **Added to section 4.2 of the protocol, version unchanged (recommended):** readers ignore unknown keys.
    - A new version of the editions: not needed, since no reader is broken by an unknown key.
