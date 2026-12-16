# Freechat private messages

**Status: design draft for #9.** Nothing implements it, and nothing in it is decided yet. Section 12 lists the decisions to take, with a recommendation for each.

The figures marked *initial* are first guesses, like those of `doc/protocol.md`. The load measurement (#6) and a test of the design on the real network would confirm or change them.

This document extends `doc/protocol.md`, called "the protocol" below. It uses its terms: member, room, edition, active identity, presence, startup delay, switch of identity.

## 1. Overview

- A **private message** goes from one member to one other member. Nobody else can read it. Third parties cannot tell which two members talk. The nodes on the path can only guess that private traffic of some kind is going on (section 3.1).
- Each member who accepts private messages publishes a **PM key**, an X25519 public key, as a property of its WoT identity (section 4.1).
- Two members compute the same **pair secret** from their PM keys, without exchanging anything (section 4.2).
- From the pair secret, each member derives a sequence of secret **slots** for each direction of the pair. A slot is a single SSK block, inserted under a KSK whose keyword only the pair knows (section 4.3). Daily **slot hints** let a reader find the latest slot after a long absence (section 4.4).
- Each slot holds one **block** of 1024 bytes. The block is encrypted with keys from a **root chain**, which a Diffie-Hellman ratchet moves forward at each round trip, for forward secrecy (section 6).
- The recipient requests the next slot of each of its contacts. The rate depends mostly on the local user's own messages, so the other party cannot set it (section 7.2).
- A first contact is announced by a **knock**: a field of the sender's room editions, random to everyone but the recipient (section 5.1). It starts a short, bounded probe. A new contact is a **message request**: nothing is acknowledged until the user accepts it (section 5.2).
- The recipient's node acknowledges what it received, and tells which slot it expects. The sender inserts the same bytes again where they are missing (section 7.3).

There is no handshake, no public inbox and no server. As for rooms, there is no history on the network.

## 2. Prior art

- **Freemail** (mail over WoT identities). From its design, in outline:
  - a *mailsite* per identity, with an RSA public key and the keyword of a public KSK inbox;
  - a **RTS** (request to send), RSA-signed and encrypted to the recipient, inserted to `KSK@<rtsksk>-<date>-<slot>`, which carries the secrets of a new channel;
  - the messages do not wait for an answer: they go at once into the **slots** of the channel. These form a hash chain (`HashSlotManager`), and the recipient polls a few slots ahead. The CTS (clear to send) only stops the resends of the RTS;
  - acknowledgements are "ack" messages inside the channel.

  What to keep: secret per-pair slots, and messages that do not wait for a round trip. What to avoid:
  - the public inbox: anyone can insert into a KSK, so it can be flooded or squatted, and everyone sees when an identity receives a new contact;
  - slots of a single channel that the nodes on the path can link to each other (section 4.7).
- The rest is from memory, not checked against their sources:
  - **Frost** posts encrypted messages on its public boards. Everyone downloads them, and the name of the recipient is shown in the clear. The content is protected, but not who talks to whom.
  - **FMS** and **Sone** have no private messages, as far as is known: their users turn to Freemail.
  - **FLIP**, the IRC proxy of the FMS ecosystem, was not checked.
- **Freetalk** has no private messages.

## 3. Threat model

### 3.1 Who may learn what

| Who | Learns | Does not learn |
|---|---|---|
| **The nodes on the path** of a request or an insert | the routing key, and in an SSK request the public key hash and the encrypted document name, in the clear. Each slot is a KSK with its own public key hash, used once: **private slots can be told apart** from room and WoT traffic, whose editions share the public key hash of their identity | the content; which pair a slot belongs to; that two slots belong to the same pair |
| **An opennet peer of the recipient** | in addition, the timing of the recipient's requests. It may see B fetch A's room edition, then a new stream of single-use requests start soon after. That suggests that A knocked B. The onset delay of section 5.2 blurs this | the content |
| **An attacker with many nodes**, tracing the source of inserts and requests (protocol, section 7.3) | which node inserts a key, or requests it, given enough samples | the content |
| **Third parties watching the WoT** | which identities accept private messages (their PM key) | who talks to whom, when, how much |
| **Other members of a room** | the room editions of each member, as today. The `Knock` field looks random to them | that a knock happened, or for whom |
| **The other party** | the messages and their times, rounded to the minute; when its own messages reached the sender's node (the acknowledgements, once the channel is accepted); the sender's ratchet public keys | the node of the sender, unless it traces it (section 3.4) |
| **Someone who later gets a PM private key, the insert URI or the WoT database** (section 3.6) | where the slots of the owner's channels are, how many blocks were exchanged and when, for the blocks still on the network; the content of the first blocks of each channel, which use the PM key (section 6.2) | the content of the later blocks, whose ratchet keys are deleted |

### 3.2 Content

- **Confidentiality:** only the two members can read a message. The block is encrypted twice: by fred, with the key of the KSK, and by Freechat, with keys of the root chain.
- **Authenticity:** the key of a block derives from the root chain of the channel. The chain starts from the pair secret and goes forward with each Diffie-Hellman of the ratchet (section 6.2). Within an established channel, a block that decrypts comes from the other member, or from someone who stole its current ratchet state.
  - **The weak point is the first epoch.** Blocks addressed to the recipient's PM key can be forged by anyone who holds the pair secret. That is whoever has either PM private key, either insert URI, or either WoT database. This includes **key-compromise impersonation**: whoever steals B's PM key can write to B as any member who has no established channel with B yet.
  - A node therefore refuses blocks addressed to its PM key once the channel is established (section 6.2), except a reset, which its user must accept (section 4.6).
- **Replay and reordering:** the slot index, both identities and a random value of the block are bound into its key and its authenticated data (section 6.1). Messages are numbered (section 7.5).

### 3.3 Metadata

- **Who talks to whom:** third parties cannot tell. The slots of a pair are KSKs with random-looking keywords, each used once, so no slot can be linked to the pair or to another slot. The PM keys are public but say nothing about pairs. There is no inbox and no handshake on a public key.
- **That someone talks privately:** the nodes on the path can tell that a request or an insert is for a single-use KSK, so they can guess that a node takes part in private traffic of some kind, Freechat or another (section 3.1).
- **When:** the other party sees the time of each message, rounded to the minute, and the time the blocks arrive. Third parties see only when a node makes single-use requests or inserts.
- **How much:** every block has the same size, 1024 bytes. Only the pair can count them, along with whoever steals the keys of section 3.6. A node on the path can count the single-use keys it sees.

### 3.4 Linkability to the node

- **Inserts:** a block is inserted from the sender's node, like a room edition. The limit "Source tracing" of the protocol (section 7.3) applies: an attacker near the node can trace the source.
- **Requests: a handle for the other party.** A room edition is requested by every reader of the room. A slot of the pair is requested only by the recipient's node, at times that are partly predictable. The other party, who knows the keys, can watch for these requests with its own nodes. Each request is a sample for tracing the recipient's node.
  - This is a **new handle**. The other party could otherwise make the recipient request keys at a rate it chooses, so the design bounds what it can trigger:
    - the fast rate depends on the local user's own messages (section 7.2);
    - a knock starts only a short probe, at most once per hour and contact, after a random onset (section 5.2);
    - dormant channels stop being polled after 30 days (section 7.2).
  - The user must still be told: talking privately with someone lets them try to locate your node.
- **Room activity:** a private message adds nothing to the room editions but the `Knock` field. It is always there, and random to all but the recipient (section 5.1).

### 3.5 Deniability

- **Content: deniable.**
  - Blocks are not signed by the WoT identity. fred does sign each SSK block, but with the key of the KSK, which both members know.
  - The keys of a block derive from secrets that both members hold, so the recipient could have written any block itself. It cannot prove to a third party who wrote it.
- **Knocks: not deniable.**
  - A knock sits in the sender's room edition, which the sender's identity signs. The recipient keeps that edition.
  - To show that the knock was meant for it, the recipient reveals the static Diffie-Hellman output of the pair, with a proof that it matches both PM keys: a DLEQ proof (equality of discrete logarithms). It does not need to reveal its private key.
  - A third party then knows, for certain, that the sender tried to contact the recipient at that time. It learns nothing of what was said.
  - Anything that the recipient can recognise inside a signed edition can be proved in this way. Whether knocks are worth this cost is question 5 of section 12.
- **WoT:** the PM key is signed with the identity. That only proves that the identity accepts private messages.

### 3.6 Data at rest, and out of scope

- **The WoT database holds the insert URIs of the own identities in clear.** The PM private key derives from the insert URI (section 4.1). A seized disk therefore gives every PM key and every pair secret. With them, the thief can:
  - find the slots and their metadata;
  - forge first-epoch blocks;
  - decrypt the first blocks of each channel, including those still in fred's client cache.

  How much of the client cache survives depends on fred's physical security level. At `MAXIMUM`, the cache is transient. The interface should point users who fear seizure to that level, and to the limits of section 7.7.
- **A compromised running node:** whoever controls it reads everything that is kept.
- **Out of scope:**
  - traffic analysis of the whole network, beyond source tracing;
  - content that identifies the person, such as a time zone given in a message.

## 4. Keys and addressing

### 4.1 The PM key

Each own identity that accepts private messages has an X25519 key pair, its **PM key**.

- **Derivation:** the private key is derived from the identity's insert URI.
  - The routing key of an insert URI is the DSA private exponent *x*, encoded with `BigInteger.toByteArray`, whose length varies. The derivation MUST use *x* as a fixed 32-byte big-endian value. The *q* of fred's DSA group has 256 bits.

  ```
  ikm     = x as 32 bytes big-endian || crypto key of the insert URI
  private = HKDF-SHA256(salt = "Freechat PM key", ikm, info = "X25519 " || generation, 32 bytes)
  ```

  - `generation` is a decimal number, 0 at first.
  - The PM key can be recomputed after the loss of Freechat's directory. The ratchet state cannot. The benefit is therefore limited to finding the channels again (section 4.6).
  - A leak of the insert URI now also exposes the first blocks and the slot metadata (section 3.6).
- **Publication:** the public key MUST be published as a property of the WoT identity:

  ```
  Freechat.PMKey = x25519:<generation>:<public key in Base64 URL-safe, without padding>
  ```

  - WoT accepts this name: Latin letters, digits and periods.
  - WoT inserts the property with the identity, signed by the identity's key, and every WoT node fetches it with the identity.
- **Checks:** a node MUST refuse a PM key that equals its own, or that of another identity it knows. A copied key would make two identities share pair secrets.
- **Opt-in:** Freechat sets the property only when the user asks to accept private messages for that identity, and only while it is the active identity (section 9). Setting a property is a public change of the identity, as adding the context `Freechat` is.
- **Withdrawal:** removing the property stops new first contacts once the other nodes see it. The node also stops reading and acknowledging the identity's channels.

**Why a WoT property** rather than a document of its own under the identity's SSK:

- Every WoT node already fetches the identity file of every identity it knows. A node that needs a PM key therefore makes no request for it.
- A request for B's PM key, made only when someone wants to contact B, would tell the nodes on its path that someone is about to contact B.

### 4.2 The pair secret

Two members A and B compute:

```
ss      = X25519(own PM private key, other's PM public key)
ids     = the two identity IDs, in ASCII byte order, joined by a line feed
K_pair  = HKDF-SHA256(salt = "Freechat PM 1", ikm = ss, info = "pair\n" || ids, 32 bytes)
K_slot  = HKDF-Expand(K_pair, "slot", 32)
K_knock = HKDF-Expand(K_pair, "knock", 32)
```

- The X25519 of Bouncy Castle 1.59 does not check for low-order points. A node MUST refuse **every** X25519 output that is all zeros, here and in the ratchet (section 6.2).
- The node stores `K_pair` with the channel when it creates it.
- Two own identities of the same node never form a pair (section 9).

### 4.3 Channels and slots

A **channel** is the pair seen from one own identity. It has two directions, one per sender. Each direction has slots numbered from 0. Slot *n* of the direction whose sender has the ID *S* is:

```
keyword(S, n) = "freechat-pm-" || hex(HMAC-SHA256(K_slot, S || "\n" || n in decimal))
slot(S, n)    = KSK@<keyword(S, n)>
```

- **Why a KSK:** fred derives the signing key and the encryption key of a KSK from the SHA-256 of its keyword (`ClientKSK.create`).
  - With a secret keyword of 256 bits, a KSK is an SSK that only the pair can insert, find or read.
  - Each slot has its own key, so nobody can link two slots, or a slot to the pair.
- **One block per slot, composed once:** a block MUST NOT be composed twice for the same slot.
  - The sender MUST write the bytes of a block to disk, with the channel, **before** its insert starts.
  - A retry of the same slot sends the same bytes. Anything new goes into the next slot.
  - The random value of the header (section 6.1) also protects against a block composed twice by accident: after a crash, with a directory restored from a backup, or with the same identity on two nodes.
- **Collision:** if the slot already holds other data, fred returns the block that is there.
  - The sender decodes it. If it is its own earlier block, the slot counts as inserted, with that block's messages.
  - Otherwise the sender moves to the next slot.
  - Only someone who knows the pair secret can cause a collision.
- **Counters:** the sender stores the next slot to use, and the recipient the next slot it expects. They never go back.
- **Fetching:** slots are fetched with the same safeguards as editions (`FredEditionFetcher`): no redirect, at most 1024 bytes, and compressed data refused.

### 4.4 Slot hints

A reader that missed many slots, or a sender that lost its counters, cannot find the latest slot by requesting slots one by one. Like fred's USK date hints, each direction publishes one **hint** per UTC day:

```
hint(S, day) = KSK@freechat-pm-hint-<hex(HMAC-SHA256(K_slot, "hint\n" || S || "\n" || day as YYYY-MM-DD))>
```

- **Content:** the text `Version=1`, `Slot=<the slot of the sender's first block that day>`, `End`, with the encoding of section 4.1 of the protocol. It is padded with zero bytes to 1024 bytes, like a block.
- **When:** after the first block of the day in that direction, with a random delay of 0 to 10 min, as a bulk insert.
- **Reading:** a reader that needs it requests the hints of the days it missed, newest first, at most 8. It then requests the slots from the newest hint forward. A slot found is followed by the next one at once, as in rooms.
- **Integrity:** only the pair can insert a hint. A false hint, by whoever holds `K_slot`, only costs a few requests: a node never trusts a hint below its own counter.

### 4.5 Replacing a PM key

The user may replace a PM key, for example after a suspected leak.

- The new key has the next generation. It is published in the same property.
- The node keeps the private keys of older generations for **60 days** (*initial*). The other nodes see the change only when their WoT fetches the new identity file, which may take hours.
- **A new generation of either key starts a new channel:**
  - a new `K_pair` and new slots, from 0;
  - new message numbers, from 0;
  - a new root chain.

  The old channel's slots and first blocks are known to the thief of the old key, so they must not carry on.
- The member who sees the change first sends a last block in the old channel, with `Moved=<generation>`. Both sides read the old channel until that block is read, or for 7 days, and then close it (section 7.2).

### 4.6 Lost state

A node may lose its state of the channels, for example when Freechat's directory is lost. The insert URI then gives back the PM key, `K_pair` and the slot keywords, but not the counters, the message numbers or the ratchet keys.

- **Slots:** the node finds its own latest slot, and the latest slot of the other member, through the hints (section 4.4). It then requests forward from there.
- **Reset:** the node sends a block with `Reset=true`, addressed to the other member's PM key, with a new ratchet key.
  - The other member's node MUST NOT accept it on its own. Such a block can be forged by anyone who holds the pair secret (section 3.2).
  - Its user is asked, as with a changed key in other messengers: "*nick* lost its conversation state, or someone holding its keys is trying to impersonate it".
- **If the user accepts:**
  - the channel restarts with a new root chain from that block;
  - the numbers of messages received in that direction are forgotten;
  - the `Expect` of the next blocks (section 6.3) tells the resetting side where to write.
- **What is lost:** the resetting side's unacknowledged messages, and its history. The resetting side does not count as having received the messages it missed: they are lost too.

### 4.7 Why per-pair slots

| | **Per-pair slots, one KSK each (proposed)** | Encrypted to the recipient, on a common board | Freemail's RTS, then slots of a channel |
|---|---|---|---|
| Where the message goes | a single-use secret KSK of the pair | the sender's own USK, or a public KSK board | a public KSK inbox of the recipient for the RTS, then slots of a channel |
| Who talks to whom | hidden; slots look single-use, but cannot be linked | own USK: hidden, but everyone sees when and how much each sender sends; Frost-style board: the recipient is often shown | everyone sees when the recipient gets a new contact; slots that share a key can be linked by the nodes on the path |
| Recipient's polling | one slot per contact | every possible sender, all the time, and a trial decryption of every message | its inbox, then slots per contact |
| First contact | a knock in a shared room (section 5.1), or slow polling | immediate, at a high cost of polling | as soon as the inbox is polled |
| Spam and flooding | only accepted identities are read, and the probes are bounded | public KSK board: anyone can flood it | anyone can flood or squat the inbox |
| Deniability | content yes; knocks no (section 3.5) | depends on signatures | RTS signed by the sender |

- The common board only works if the recipient follows every possible sender at the rate of a conversation. That costs far more than a room.
- Freemail's inbox leaks first contacts and invites flooding.
- Per-pair slots leak to third parties only that some private traffic exists. Their problem is the first contact, which section 5 addresses.

## 5. First contact

The recipient does not know who will write to it, and cannot request the slots of every accepted identity at the rate of a conversation.

### 5.1 The knock

A new key of the room editions, `Knock`, tells one member present in the room that the author wants to talk.

- **Value:** 16 bytes, in Base64 URL-safe without padding: 22 characters.
- **Always there:** every room edition of an identity that has a PM key MUST hold a `Knock`.
  - When the author has no knock to make, the value is a **dummy**: the first 16 bytes of `HMAC-SHA256(local secret, identity ID || "\n" || room || "\n" || edition)`, with a secret kept by the node.
  - It is deterministic, so that an edition composed again (protocol, section 5, "Failed inserts") keeps the same value. A random value that changed into a real knock would give the knock away.
- **Knock for B,** in edition *e* of A in room *r*:

  ```
  Knock = the first 16 bytes of HMAC-SHA256(K_knock, "knock\n" || r || "\n" || e in decimal)
  ```

- **Check:** for each edition of a member A that it reads, the node of B computes the knock A would make for B, and compares it with the field. This costs one HMAC per edition, with `K_pair` kept for each member.
- **When A knocks for B:**
  - A has something to send to B;
  - A has received no block from B in the last 7 days;
  - and B is present in a room where A is.
- **Which editions:** A puts the knock into its next editions in that room, of any kind. It stops when a block of B arrives, or after 3 editions or 30 min. With several knocks to make, A takes them in turn, one per edition.
- **Unanswered:** after 3 knocks without a block of B, A stops knocking for B for 24 hours. The messages stay queued, and the interface says that B was not reached yet.
- **No edition of its own:** a knock waits for the next edition that A publishes in the room: a message, a follow-up, or a presence edition, at most 10 min later. An edition inserted only to carry a knock, out of A's usual rhythm, would tell the room that A did something private at that moment (question 7).
- **Unknown keys:** a reader that does not know private messages ignores `Knock`, as the protocol says of unknown keys (section 4.1).
  - Its 29 bytes leave less room for repeated messages and `Seen` entries.
  - In the filling order of the protocol's section 4.1, `Knock` belongs to the fields that are always there.

### 5.2 Probes and message requests

- **Probe:** a knock that B's node accepts (section 8) starts a **probe** of the channel with A. The probe requests slots *n* and *n* + 1 every 20 to 30 s, for 3 min.
  - It starts after a random **onset delay** of 0 to 3 min (*initial*), so that a peer of B cannot match the start of the requests with the edition of A that B just fetched (section 3.1).
  - A contact can start at most one probe per hour.
- **Message request:** a channel that the user has not accepted yet is a message request.
  - Its messages are shown as such. The node sends **no acknowledgement**, not even `Expect`, until the user accepts. The sender therefore learns nothing: neither that B's node is running nor that B read anything.
  - The user accepts by answering, or with an explicit command.
  - After the probe, an unaccepted channel is polled every 10 min for one day, then closed. A later knock starts a new probe.
- **Accepted channel:** it follows the states of section 7.2.

### 5.3 Without a shared room

Without a shared room, a knock is impossible. If the user allows it, B's node requests slots 0 and 1 of the direction from A to B every **60 min** ± 6 min (*initial*). It does so for every identity A from which it accepts such a first contact (section 8). Polling slot 1 as well covers a slot 0 whose block was lost or whose key collided.

- A first message then arrives after 30 min on average, and up to about an hour.
- Each identity polled in this way gets a tracing handle on B's node (section 3.4). This is why it is off by default and limited to identities the user trusts directly (question 9).

## 6. Encryption

### 6.1 Format of a block

A block is exactly **1024 bytes**: it fills one SSK block, and every block has the same size.

| Offset | Bytes | Content |
|---|---|---|
| 0 | 1 | Format version: `1`. |
| 1 | 32 | The sender's ratchet public key for this block (section 6.2). |
| 33 | 8 | The ID of the recipient's key that the sender used: the first 8 bytes of the SHA-256 of that public key. |
| 41 | 16 | A random value *R*, fresh for each block. |
| 57 | 951 | The encrypted payload. |
| 1008 | 16 | The GCM tag. |

**Payload:** 2 bytes of length *L*, big-endian, then *L* bytes of text, then zero bytes up to 951 bytes. The text has the encoding of section 4.1 of the protocol, at most **949 bytes**.

**Keys of a block** sent by *S* in slot *n*, with ratchet key *X*:

```
okm   = HKDF-SHA256(salt = RK(X), ikm = R,
                    info = "block\n" || S || "\n" || n in decimal || bytes 0 to 56 of the block, 44 bytes)
key   = okm[0..32]    AES-256
nonce = okm[32..44]   GCM nonce
AAD   = bytes 0 to 56 of the block || the two identity IDs, as in section 4.2 || n in decimal
```

`RK(X)` is the root key of the ratchet key *X* (section 6.2).

- **Cipher:** AES-256-GCM, with Bouncy Castle's `GCMBlockCipher(new AESEngine())`. Before Java 8u161, the JDK refuses AES-256 without the unlimited policy files.
- **Nonce reuse:** a key and nonce used for two different payloads would break GCM. They depend on *R*, so a block composed twice by accident still gets new ones. The rule of section 4.3 still holds: the bytes are stored before the insert, and a slot is never composed twice on purpose.
- **Validation:** a node drops a block, and logs it, if:
  - it is not 1024 bytes;
  - it has another version;
  - it names a recipient's key the node does not hold;
  - it is addressed to the PM key in an established channel, and is not a reset (section 6.2);
  - it fails the tag;
  - or its payload breaks section 6.3.

  A dropped block still counts as read: the node goes on with the next slot.

### 6.2 Root chain and ratchet

The key of a block depends on a **root chain**. It starts from the pair secret, and each Diffie-Hellman between ratchet keys moves it forward. The members delete these ratchet keys after use.

- **Ratchet keys:** each member has, for each channel, ratchet key pairs that it generates at random. The header of a block holds the sender's ratchet public key *X* and the recipient's key *Y* that *X* answers.
- **One recipient key per ratchet key:** a member uses each of its ratchet keys with a single key of the other member. It generates a new ratchet key *X'* whenever it reads, in a valid block, a ratchet key *Y'* of the other member that is newer than the one it answers. "Newer" follows the order of the slots, not the order of reading. *X'* answers *Y'*. This is one step per round trip.
- **Root keys:** each ratchet key has a root key:

  ```
  RK(PM key)  = K_pair
  RK(X)       = HKDF-SHA256(salt = RK(Y), ikm = X25519(X, Y), info = "root", 32 bytes)
                where Y is the key that X answers
  ```

  The X25519 is computed by the sender with its private *X*, and by the recipient with its private *Y*. An all-zero output is refused (section 4.2). Both members store the root keys of the ratchet keys that are still in use.
- **First blocks:** before reading any ratchet key of the other member, the sender answers the other's PM key. Two members who start at the same time each answer the other's PM key. The rules above still give each block a single root key.
- **Established channel:** once a node has read a valid block of the other member that answers one of its *ratchet* keys, it MUST refuse blocks addressed to its PM key in that channel, except a reset (section 4.6). Such blocks can be forged by anyone who holds `K_pair`.
- **Deletion:**
  - A member keeps a ratchet private key and its root key until the other member's blocks answer a newer key, and every earlier slot has been read or abandoned. It MUST then delete them.
  - In any case, it MUST delete them 30 days (*initial*) after they were replaced.
- **What forward secrecy covers:**
  - Once the keys of an epoch are deleted, nobody can compute the keys of its blocks, even with both PM private keys. An epoch is the time a ratchet key is in use.
  - The thief of a PM key, of the insert URI or of the WoT database still gets the slot metadata, and the content of the first epoch (section 3.6).
- **Granularity:** forward secrecy holds **per epoch**, not per message.
  - Signal's Double Ratchet adds a symmetric chain that changes the key at each message. This design does not.
  - A thief of the current state reads every block of the current epochs, and of the older epochs whose keys are not deleted yet.
  - A symmetric chain could be added later, at the cost of keeping skipped keys for lost slots.
- **Recovery:** after a theft of the ratchet state, the next round trip uses new ratchet keys. A thief who only took a snapshot cannot compute them. A thief who still holds the ratchet state of the current epoch can carry on forging its blocks until the epoch ends.

### 6.3 Fields of the payload

| Key | Presence | Value |
|---|---|---|
| `Version` | always | `1`. |
| `Time` | always | Time of the composition of the block, in seconds UTC, rounded down to the minute. |
| `Ack` | optional | The highest message number *N* such that every message of the other member up to *N* was received. Absent if none was, or while the channel is a message request. |
| `Expect` | optional | The next slot the sender expects from the other member. Absent while the channel is a message request. |
| `Reset` | optional | `true` in the block that restarts a channel after a loss of state (section 4.6). |
| `Moved` | optional | The new generation of a PM key: the last block of a channel replaced by a new one (section 4.5). |
| `Message.<i>.Number` | per message | As in section 4.2 of the protocol: numbered from 0 per direction, growing by 1, never going back. |
| `Message.<i>.Time` | per message | When the member sent it, rounded down to the minute. |
| `Message.<i>.Text` | per message | Section 4.4 of the protocol: at most 400 bytes. |
| `Message.<i>.Action` | optional | `true` for `/me`, or `false`. |

There is no `Room`, `Presence`, `Topic` or `Seen`. Unknown keys are ignored.

### 6.4 Size

With 949 bytes of text, a block always holds one message of 400 bytes with its fields, `Ack` and `Expect`. Two messages of 400 bytes do not fit:

- each one takes about 463 bytes with its fields;
- `Version`, `Time`, `Ack`, `Expect` and `End` take about 50 more.

Usual chat lines are much shorter, and several fit in a block. A longer line is split into several messages, as in rooms.

### 6.5 Primitives available to a plugin

Freechat runs on Java 8, like Hyphanet, so it cannot rely on the X25519 of the JDK, which came with Java 11. What fred ships is enough:

| Need | Source |
|---|---|
| X25519 | `org.bouncycastle.math.ec.rfc7748.X25519`, in the `bcprov-jdk15on-1.59` that fred puts on the node's class path. It has no low-order check: Freechat checks every output (section 4.2). |
| HKDF | `org.bouncycastle.crypto.generators.HKDFBytesGenerator` (same jar) |
| AES-256-GCM | `GCMBlockCipher(new AESEngine())` of Bouncy Castle, which does not depend on the JDK's policy files |
| HMAC-SHA256, SHA-256 | the JDK (`HmacSHA256`), or fred's `freenet.crypt.SHA256` and `HMAC` |
| Random numbers | the node's `RandomSource`, or `SecureRandom` |
| KSK insert and request | `HighLevelSimpleClient`, as for the editions, with a `KSK@` URI |

- The `rfc7748` classes are a low-level API, which later versions of Bouncy Castle still have.
- Should they go away, `freenet.crypt.ECDH` on P-256 is a fallback. Its public keys take 33 bytes compressed instead of 32, so the header would grow by one byte.
- There is no signature, hence no need for Ed25519, which Bouncy Castle 1.59 lacks.

## 7. Delivery

### 7.1 Sending

Like the room editions, all blocks are inserted with `RealTimeFlag=true`, from the active identity only (section 9). Hints are bulk inserts (section 4.4).

| Event | Block inserted |
|---|---|
| The user sends one or more messages to the contact | One block in the next slot, **2 to 8 s** after the first message, at random. It holds every message sent to that contact during the delay, then the unacknowledged ones, as space allows. |
| **Follow-up:** 20 to 30 s after a block with new messages, if no other block followed and no `Ack` covers them yet | One block in the next slot, repeating the unacknowledged messages. As in rooms, it catches a lost ULPR offer. Nodes that saw a request fail refuse the same key for a while (`RECENTLY_FAILED_TIME`, 5 min, in fred), but the next slot is a new key. |
| **Acknowledgement:** messages were received in an accepted channel, and no block went to the contact since | One block with `Ack` and `Expect`, and no message, **30 to 90 s** (*initial*) after the reception, at random. A block with messages sent meanwhile carries them instead. A block with no message is never acknowledged. |
| **Retry:** messages are still unacknowledged 5 min, then 30 min, after the last block that held them | One block in the next slot, repeating them. |
| **Re-insert:** the contact's `Expect` is lower than slots that the sender wrote and are not acknowledged | The **stored bytes** of those slots, inserted again unchanged, from the `Expect` up, at most 8 slots, at most once per 6 hours. |

- **Repetition:** the unacknowledged messages are repeated oldest first, since the oldest one holds back the cumulative `Ack`. New messages come before repeated ones, oldest first, as in rooms.
- **Failure:** a message unacknowledged **7 days** (*initial*) after it was sent is shown as not delivered, and no longer repeated. The interface uses this limit. The recovery of section 7.3 is what makes it reachable after a long absence of the recipient.
- **Failed inserts:** a block whose insert failed for a transient reason is inserted again in the same slot, with the same bytes. For a collision, see section 4.3.
- **Stored blocks:** the sender keeps the bytes of a block until every message in it is acknowledged, or has failed.

### 7.2 Polling

The recipient requests the next slot it expects of each contact itself, like the editions of present members, and does not rely on fred's polling. The rate depends on the state of the channel:

| State | When | Requests |
|---|---|---|
| **Active** | the **local user** sent a message to the contact in the last 5 min | slot *n* and slot *n* + 1, every **20 to 30 s**, at random |
| **Probe** | a knock accepted (section 5.2) | *n* and *n* + 1 every 20 to 30 s, for 3 min, after an onset of 0 to 3 min; at most once per hour and contact |
| **Recent** | a message exchanged, in either direction, in the last 7 days | slot *n* every **10 min** ± 1 min; *n* + 1 every third time |
| **Request** | a message request, after its probe (section 5.2) | *n* every 10 min, for one day; then closed |
| **Dormant** | no message for 7 to 30 days (*initial*) | slot *n* every **60 min** ± 6 min; *n* + 1 every third time |
| **Closed** | no message for 30 days, or closed by the user | none; a knock starts a probe |
| **Stranger** | only if the user allows first contacts without a shared room (section 5.3) | slots 0 and 1 every **60 min** ± 6 min |

- **Only the local user's messages raise the rate.** The other party cannot keep the recipient in the fast state by writing to it (section 3.4).
  - A message received in the *recent* state waits up to 10 min.
  - Once the local user answers, the channel is active on that side, and the conversation runs at room speed.
- **The user's screen plays no part:** the rates do not depend on whether an IRC client is connected, or a conversation is open (section 9).
- **Catching up:** when a request finds a block, the node requests the next slot at once.
- **Lost slots:** when slot *n* + 1 is found while *n* was not, the node reads *n* + 1, requests *n* once more, then abandons it. The messages of a lost block are repeated in later blocks.
- **Closing:** the user can close a channel. The node then stops polling it and deletes its ratchet keys. It keeps the counters, so that no slot is ever used twice. A closed channel opens again when the user writes, or when a knock is accepted.

**fred's figures:**

- In fred, a request that failed leaves ULPR entries on its path. They live for at most 60 min (`FailureTable.MAX_LIFETIME`), in an LRU of 20,000 entries.
- An offer is made only within 1 hour of the request (`MAX_TIME_BETWEEN_REQUEST_AND_OFFER`). Nodes refuse a request that just failed for 5 min (`RECENTLY_FAILED_TIME`), and reject one for 3 min (`REJECT_TIME`).
- The first measurement (epic #1) observed that offers stopped arriving after about **14 min** without a new request. That is a measurement, not a constant of fred.
- So the *recent* rate of 10 min should keep offers coming. The rate of 60 min sits at fred's limit, and is plain polling. #6 should check both.

**Cost of polling,** per minute, with *a* active, *r* recent and *d* dormant contacts, and *s* strangers polled:

```
about 4.8·a + 0.13·r + 0.02·d + 0.033·s requests
```

- With 2 active, 15 recent and 40 dormant contacts, and no strangers, this gives about 13 requests per minute.
- 50 strangers trusted directly would add about 2.
- Reading a room with 30 active members present costs about 70.
- A probe costs about 14 requests, and a message request about 150 over its day.

### 7.3 Recovery after an absence

A recipient whose node was off, or that stopped polling a channel, may find that the slots it expects have left the network. The sender's retries may then sit in slots it would never request. Three means get it out:

1. **Probing ahead:** at the end of the delay at startup (section 9), the node requests *n* and *n* + 1 of each channel that is not closed, spread over 10 min.
2. **Hints:** if the node was off for more than a day, or a probe finds nothing while the contact shows signs of life, the node reads the contact's hints of the missed days, at most 8 (section 4.4). It then reads forward from the newest hint.
3. **`Expect`:** once the channel is accepted, the recipient sends a block with its `Expect`, at most once per 6 hours. The sender then inserts again the stored bytes of the slots from there (section 7.1).

Hints and `Expect` also cover several collisions in a row, and the loss of counters (section 4.6).

The lifetime of a block on the network is **not known**. "Gone after a few days" is a guess, to be measured in #6. Recovery must not rely on it either way.

### 7.4 Acknowledgements

- `Ack` is cumulative, on message numbers, not slots.
- It means that the node received the messages, not that the person read them.
- Freechat MUST NOT publish read receipts or typing notifications. They would tell when the person is at the screen, which section 7.1 of the protocol hides.
- A message request is never acknowledged (section 5.2).
- The sender shows a message as *delivered* once an `Ack` covers it.

### 7.5 Order and duplicates

- A node drops a message whose number it has already received from that contact. A reset (section 4.6) or a new channel (section 4.5) starts the numbers again.
- Messages are shown by their `Time`, then by number, the two directions merged.
- A gap in the numbers is not waited for: later messages are shown at once, and the missing ones arrive repeated.

### 7.6 Times

- Times are rounded down to the minute, as in the protocol, section 7.1.
- Unlike rooms, a message older than 25 min is still shown. A recipient whose node was off reads it later, with its own time, marked as late.
- A `Time` in the future is treated as the time of reception, as in rooms.

### 7.7 Storage

- **On the sender's side:** the unacknowledged messages and the bytes of their blocks are on disk with the channel. They are needed for the retries (section 7.1) and against nonce reuse (section 4.3).
- **On the recipient's side:** messages received while no interface is connected are kept, and shown when one connects, as in rooms.
- **Physical security level:**
  - At fred's `MAXIMUM` level, everything stays in memory only. A restart then loses unread messages and unacknowledged ones.
  - At other levels, the unread messages are kept on disk until shown, then deleted, and at most 30 days. Everything on disk is encrypted with fred's master keys, if fred gives a plugin access to them. That is to be checked.

  See question 11.

## 8. Spam and abuse

- **First contact:** B's node acts on a knock of A only if:
  - A has a PM key and is not ignored;
  - A's Score, in the view of B's active identity, is **0 or more**, as for reading the room: whoever can talk to you in a room can knock;
  - a knock costs B a probe of about 14 requests, at most once per hour per contact (section 5.2);
  - a new contact stays a message request, unacknowledged, until the user accepts it.
- **Without a shared room:** stranger polling is off by default. When it is on, only identities the user trusts directly are polled (question 9).
- **Existing channel:** a contact whose Score falls below 0 is no longer read, as in rooms. Its blocks are not acknowledged.
- **Ignore list:** the local ignore list of the protocol, section 2, covers private messages.
  - The node stops reading the channel, checking knocks and acknowledging.
  - It publishes nothing. The sender cannot tell an ignore from an offline recipient, except that the recipient keeps appearing in rooms.
- **Rate limits on reception** (*initial*):
  - at most 5 probes per hour in all; further knocks are ignored for that hour, and the user is told;
  - a contact that fills more than 30 slots in 10 min goes back to the *recent* rate for an hour, and the user is told.
- **Rate limits on sending** (*initial*):
  - at most 10 new channels per hour and identity;
  - at most one block per 5 s per channel, follow-ups and retries included.
- **Trust:** Freechat never changes a trust value without an explicit request of the user, since a WoT trust is public. The user may give a negative trust to a spammer, which the interface offers with that warning.

## 9. Interaction with the anonymity rules

**One active identity (protocol, section 7.2).**

- Only the active identity inserts blocks, of every kind: messages, follow-ups, acknowledgements, retries, hints. Only its room editions carry knocks.
- Only its channels are read. The channels of the other own identities are neither read nor written. Their contacts' messages wait on the network, and in the contacts' retries, until the identity is active again.
- A PM key is set or removed only while the identity is active: a WoT insert of the identity is a public event.
- Two own identities of a node never talk to each other: Freechat refuses it.
- Each own identity has its own PM key, derived from its own insert URI, its own channels and its own dummy knocks. Nothing in a block reflects the node rather than the identity.

**Switching to another identity.**

- When the switch starts, the old identity stops at once: no block, no request of its slots, no acknowledgement.
- Its queued messages are not sent. They are kept as local drafts that the user can send again explicitly (question 12).
- The new identity's channels are neither read nor written until the switch completes. The requests of its slots belong to that identity alone, so starting them early would show the switch before its 25 to 30 min have passed.

**Delay at startup (protocol, section 7.1).**

- For private messages, reading waits too: requests of the slots and inserts start only at the end of the same delay of 0 to 5 min as the rooms.
- Acknowledgements, or requests of the slots, made the second the node starts would tell the contacts when it restarted.
- Room editions are still read at once, since their requests are not tied to an identity.

**Insert delay, batching, rounded times.**

- A block waits 2 to 8 s after the first message, and holds every message sent to that contact meanwhile.
- Acknowledgements wait 30 to 90 s, whether or not the user is at the screen.
- All times are rounded down to the minute.

**Can a private message link two identities of the same node?**

- **Not by its keys or content:** they are separate per identity, as said above.
- **By timing, as rooms already do:** a contact who writes to two identities of the same node sees one stop acknowledging when the other starts, 25 to 30 min later. This is the limit "Switches of identity" of the protocol, section 7.3.
- **By requests:** a contact of both identities, with nodes of its own, can try to trace the requests of each, and find the same node (section 3.4). This is the limit "Source tracing" of the protocol, section 7.3.
- **By the user:** the person may write the same way, or tell the same things, to both. No protocol can prevent it.

**Limits to add to the protocol, section 7.3, and to the welcome message of the IRC server:**

- a private conversation lets the other party look for your node, through your requests of its slots;
- the nodes on the path can tell that your node takes part in some private traffic, though not with whom;
- a knock can be proved to be meant for its recipient, without the recipient giving up its key;
- a seized disk, a leaked insert URI or a stolen PM key reveals when and how much the owner talked with each contact, and the first blocks of each channel, but not the later blocks.

## 10. User interface

### 10.1 IRC

| Command | Today | With private messages |
|---|---|---|
| `PRIVMSG nick :text` | `531`: "Private messages are not supported yet" | Queued for the member. The client opens a query window as for any IRC server, and `echo-message` shows the message at once. |
| `PRIVMSG nick :\x01ACTION text\x01` | `531` | An action, `Action=true`. |
| any other CTCP to a nick (`VERSION`, `PING`, `TIME`, DCC) | refused | Never published: dropped with a NOTICE, as in rooms. |
| `NOTICE nick :text` | ignored | Still ignored, never published: clients send NOTICEs on their own. |
| `WHOIS nick` | identity, Score, trust | Adds a line: accepts private messages or not. |

- **Refusals:**
  - `401` if the nick names no member.
  - `531` with the reason otherwise: the member has no PM key; the active identity does not accept private messages; a switch of identity is in progress; the target is an own identity; the member is ignored.
- **Reception:** `:nick|LXR1!… PRIVMSG <own nick> :text`, with the `server-time` tag set to the message `Time`. The nick of a member who is in no shared room is built like any other.
- **Message requests:** they arrive like any query, preceded by a NOTICE. The NOTICE says that the sender is not a contact yet, and that answering accepts it.
- **Status:** IRC has no delivery receipt. The server sends a NOTICE in the query window only when it matters:
  - not reached yet, after unanswered knocks;
  - not delivered after 30 min ("the member may be offline");
  - failed after 7 days.

  Messages sent during the delay at startup are not refused: they wait for its end, as in rooms.
- **Resets** (section 4.6) are shown as a NOTICE that asks the user to accept or refuse, with a command of the server.

### 10.2 Web interface

- `/msg nick text`, typed in a room, sends a private message, and shows a notice in the room with a link to the conversation. It is no longer refused.
- `/query nick` opens the conversation page; `/query nick text` also sends `text`.
- **Conversation page:** like a room page.
  - Each own message has a mark: waiting (delay at startup, insert delay), published, delivered, not reached yet, not delivered yet, failed.
  - Buttons to accept a message request, to accept or refuse a reset, and to close the conversation.
- **Room list:** the conversations, with their unread messages and the message requests.
- **Identity page:** "Accept private messages" for the active identity.
  - It warns that this publishes a WoT property, that the change takes time to reach the other nodes, and gives the limits of section 9.
  - It also offers to replace the PM key, and the option of first contacts without a shared room.
- **Member names** in rooms offer a link to a private conversation, when the member has a PM key.

## 11. Costs

- **Per message burst:** one block, plus a follow-up, plus an acknowledgement from the other side unless it answers. That is 2 to 3 SSK inserts per burst, against 2 for a room message.
- **Hints:** at most one bulk insert per day and direction, on days with blocks.
- **Polling:** section 7.2. The *recent* contacts cost one request per 10 min each. Dormant channels stop after 30 days.
- **Knocks:** 29 bytes in every room edition of a member with a PM key, and one HMAC per edition read.
- **Computing:** one X25519 per pair, kept with the channel or in memory for the members read, and one per ratchet step.
- **Storage:** per channel, a few hundred bytes of state, plus the unacknowledged blocks and the unread messages.

## 12. Open questions

Each question lists the options, with the recommendation first.

1. **Addressing.**
   - **Per-pair KSK slots from a static Diffie-Hellman, one key per slot, with daily hints and knocks (recommended):** third parties cannot tell who talks to whom.
   - Freemail's RTS: a public inbox that leaks first contacts and can be flooded.
   - A common board encrypted to the recipient: either costly polling of every sender, or visible pairs.
2. **Where the PM key is published.**
   - **A WoT property (recommended):** no request reveals who is about to contact whom, and the key comes signed with the identity.
   - A document under the identity's SSK: it changes faster than WoT, but the request for B's key tells the nodes on its path that someone is about to contact B.
3. **Origin of the PM private key.**
   - **Derived from the identity's insert URI, with a generation (acceptable, recommended):** no backup is needed to find the channels again. The benefit is limited, though:
     - the ratchet state is still lost with the directory, and the other side must accept a reset (section 4.6);
     - a leaked insert URI now also exposes the first blocks and the slot metadata.
   - Random, stored by Freechat: independent of the insert URI, but lost with the directory, which loses every channel.
4. **Forward secrecy in the first version.**
   - **Yes (recommended):** the root chain and the per-epoch ratchet of section 6.2, and the random value per block of section 6.1. This costs 56 bytes per block, and changing the format later would need both sides to upgrade. A symmetric chain per message can come later.
   - No: static keys only, simpler, but every message is exposed to a later theft of a PM key.
5. **Knocks at all.**
   - **Yes, with their limit stated to the user (recommended):** they are the only fast first contact. They prove, to anyone the recipient chooses to show, that the sender tried to contact it (section 3.5).
   - No knocks: no proof of contact is possible. Members can then only meet through stranger polling (question 9), or by agreeing in a room to trust each other directly.
6. **Threshold for a knock.**
   - **A Score of 0 or more, with bounded probes and message requests (recommended):** whoever can talk in the room can knock. A knock costs the recipient a short probe, and the sender learns nothing until the user accepts.
   - A Score above 0, without message requests: fewer unwanted contacts, but newcomers cannot write until someone trusts them.
7. **Latency of a knock.**
   - **Wait for the next edition in the room, at most 10 min (recommended):** nothing shows. The first message takes a few minutes, then the conversation runs at room speed.
   - Insert an edition at once: about 30 s, but the room sees an edition out of the member's rhythm, which tells that it did something private at that moment.
8. **Hiding the start of a probe from the peers of the recipient.**
   - **A random onset of 0 to 3 min (recommended):** cheap. It blurs a single event, but not a long series.
   - Cover streams: requests of random single-use KSKs at random times, so that real probes do not stand out. Better, but costly. Consider it after #6.
9. **First contact without a shared room.**
   - **Off by default; when on, only identities the user trusts directly, with slots 0 and 1 polled every 60 min (recommended).**
   - Every identity with a Score above 0: more reach, but each one polled gets a tracing handle on the node.
10. **Polling of dormant channels.**
    - **Stop after 30 days without a message; a knock or the user opens them again (recommended).**
    - Poll every hour forever: every past contact keeps an online test and a tracing handle.
11. **Messages on disk.**
    - **At fred's `MAXIMUM` physical security level, memory only. Otherwise, unread messages on disk until shown, then deleted, and at most 30 days, encrypted with fred's master keys if a plugin can use them (recommended).** Unacknowledged outgoing messages and their blocks are on disk too, for the retries.
    - Memory only at every level: a restart loses unread messages that the sender sees as delivered.
    - Full history on disk: convenient, but a seized disk reveals the conversations.
12. **Queued messages at a switch of identity.**
    - **Kept as local drafts, which the user can send again explicitly (recommended):** nothing is published long after the user asked, and nothing is lost.
    - They fail.
    - They wait until the identity is active again, and go out then, which may surprise the user.
13. **Delivery horizon.**
    - **7 days as the limit shown to the user, with the recovery of section 7.3 (recommended).**
    - Longer: more retries, more load, and the blocks' lifetime is unknown.
14. **Opt-in.**
    - **Off by default, per identity, enabled by the user (recommended):** publishing the property is a public change of the identity.
    - On with the context `Freechat`: simpler, but it changes the identity without an explicit request.
15. **A reset by the other side** (section 4.6).
    - **Only with the user's explicit acceptance (recommended):** a reset can be forged by anyone who holds the pair secret.
    - Accepted automatically: smoother after a lost directory, but open to impersonation.
16. **The `Knock` key in the room editions.**
    - **Added to section 4.2 of the protocol, with the version unchanged (recommended):** readers ignore unknown keys.
    - A new version of the editions: not needed, since no reader is broken by an unknown key.
