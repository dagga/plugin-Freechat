# Measurements on the real network

**Status:** three short runs of issue #5 (latency) were made on 2027-01-01 and 02, see section 8: the two variants, the local checks, then the overlap with the local checks. Since then, the plugin took the overlap and three corrections of its reader: a control run is proposed in section 3, **not approved yet**. The long runs of #5 and those of #6 (load of a room with 10 to 30 members) are prepared, not run. Every run inserts from a real node, so **each one needs the user's approval first**.

The tool is in `tools/measure/`. It is never part of `Freechat.jar`.

## 1. What is measured

### Hypotheses

| | Hypothesis | From |
|---|---|---|
| H1 | With the mitigations, a message is received in about 1 min in the worst case | epic #1, section 3 |
| H2 | About 1 edition in 6 loses its ULPR offer, and the follow-up catches it within about 30 s | epic #1, sections 2 and 3 |
| H3 | A request repeated every 20 to 30 s really leaves the node. It may not: after failures, fred can answer `RECENTLY_FAILED` (code 30) by itself for some minutes | fred's `FailureTable` and `PeerManager` |
| H4 | A room can hold between a few dozen and about a hundred present members | epic #1, section 4 |

### Three variants

Reading the plugin before the first run showed two differences from the epic, which change what H1 and H2 can give:

- **One insert at a time.** `Publisher` waited for the end of an insert (median 74 s in the epic) before the next one in the same room, and counted the 20 to 30 s of the follow-up from that end. The epic overlapped its inserts and counted from the message.
- **Only the next edition was requested.** While edition N was missing, `RoomReader` did not request N+1 before 12 min of silence. A follow-up in edition N+1 therefore could not replace a lost edition N quickly.

So the tool measured P and O, and the plugin has now become N:

| Variant | Options | Behaviour |
|---|---|---|
| **P**, the plugin until 2027-01-02 | `--no-overlap --no-look-ahead --no-fixes` | as above |
| **O**, overlap and look-ahead, as measured on 2027-01-02 | `--no-fixes` | inserts overlap without a limit, the follow-up is counted from the start of the insert, and each empty round also requests N+1 |
| **N**, the plugin now | none | O with the rules below |

What N adds to O:

- **Author:** at most 5 inserts at the same time in a room. The first edition is alone, and so is a presence edition, which is counted from the end of the last insert. After a failed insert, nothing new starts until the failed editions are inserted again, one at a time. Inserts which were in flight together count as one failure, so the delay before the next try does not grow for each of them.
- **Skipped editions:** each one is requested once at the end of every round, for 10 min, at most 8 of them, as long as the numbers of the messages read before and after it show that it may hold a missing one.
- **Failed requests:** after a code other than 13 and 30, the next round comes after 20 to 30 s, also in an idle room, at most 3 times in a row. Only a round which comes to its end without such a failure starts this count again.
- **Local checks during a request** too, except for the edition which it requests: fred ends the request itself when that edition arrives. They also look for the skipped editions which may hold a missing message. An edition found so moves the next round only if it is the awaited one, found between two rounds, and wakes up an idle room.

**With the local checks** (section 6 of `protocol.md`), the reader of variant P looks in its datastore for the edition it waits for. The readers of O and of the plugin now look for N, then for N+1. This only works because its rounds request both: ULPR only brings an edition which was requested before. In variants P and O, an edition N which was skipped is read back in the next round, only if one of its messages is missing, and it is requested once only.

### What the arithmetic already says

The plan simulates the schedules with an edition that can be fetched after exactly 18 s and an insert that ends after exactly 74 s (the medians of the epic), without any loss. One author per gap, 90 messages every 20 s and 25 every 15 min, seed 1. **These are not measurements.** A real reception varies around 18 s, and losses make it worse:

| Simulated, from the sending of the message | median | p90 | max | within 1 min |
|---|---|---|---|---|
| Variant P, a message every 20 s | 67 s | 102 s | 115 s | 39 % |
| Variant P, a message every 15 min | 65 s | 97 s | 130 s | 32 % |
| Variant O, a message every 20 s | 41 s | 50 s | 91 s | 98 % |
| Variant O, a message every 15 min | 75 s | 119 s | 140 s | 36 % |

- In an active room, variant P mostly waits for its own previous insert.
- In an idle room, both variants wait for the next request, which comes every 1 to 2 min. **H1 cannot hold for the first message after a silence with these intervals**, even without any loss.

These numbers are without the local checks. The same simulation with the medians measured since (an edition arrives after 23 s, an insert takes 57 s, a request 10 s), 30 seeds, still without loss and **still not a measurement**:

| Simulated, from the sending of the message | 20 s: median / p90 | within 1 min | 2 min: median / p90 | within 1 min | 12 min: median / p90 | within 1 min |
|---|---|---|---|---|---|---|
| P, without local checks | 82 / 110 s | 15 % | 66 / 107 s | 35 % | 91 / 137 s | 22 % |
| P, with local checks | 61 / 87 s | 47 % | 39 / 75 s | 77 % | 30 / 42 s | 95 % |
| O, without local checks | 72 / 118 s | 30 % | 61 / 82 s | 48 % | 93 / 140 s | 17 % |
| **O, with local checks** | **40 / 49 s** | **99 %** | **32 / 49 s** | **100 %** | **30 / 40 s** | **100 %** |

- Of these four, only variant O with the local checks could hold H1 in an active room.
- **Its cost:** in the stream of 20 s, 2.3 times the inserts and 1.5 times the requests of variant P with the local checks. This matters for #6.

**The plugin now (N).** The same medians and 30 seeds, all with the local checks. Here a request also ends as soon as its edition arrives, as in fred, so P and O differ a little from the table above. "Failures": 5 % of the requests end with code 15 after 24 s. "Varying": each edition arrives after 10 to 60 s, drawn at random, so editions overtake each other. **Still not a measurement:**

| Simulated, from the sending | Variant | 20 s: median / p90 / max | within 1 min | 2 min: median / p90 / max | within 1 min | 12 min: median / p90 / max | within 1 min |
|---|---|---|---|---|---|---|---|
| Arrival after 23 s | P | 58 / 80 / 127 s | 54 % | 34 / 72 / 82 s | 79 % | 29 / 35 / 124 s | 96 % |
| | O | 30 / 41 / 61 s | 99 % | 30 / 38 / 41 s | 100 % | 30 / 35 / 43 s | 100 % |
| | **N** | 30 / 49 / 73 s | 96 % | 29 / 33 / 41 s | 100 % | 29 / 32 / 42 s | 100 % |
| Failures | P | 60 / 90 / 161 s | 49 % | 33 / 73 / 94 s | 77 % | 29 / 39 / 147 s | 95 % |
| | O | 35 / 79 / 161 s | 80 % | 30 / 40 / 56 s | 100 % | 30 / 34 / 49 s | 100 % |
| | **N** | 31 / 63 / 105 s | 87 % | 29 / 34 / 57 s | 100 % | 29 / 33 / 44 s | 100 % |
| Varying | P | 69 / 99 / 137 s | 30 % | 51 / 93 / 114 s | 62 % | 44 / 65 / 151 s | 78 % |
| | O | 47 / 63 / 92 s | 82 % | 41 / 60 / 72 s | 89 % | 41 / 61 / 75 s | 88 % |
| | **N** | 47 / 67 / 108 s | 77 % | 41 / 59 / 69 s | 93 % | 41 / 59 / 67 s | 90 % |
| Varying, failures | P | 72 / 103 / 161 s | 28 % | 52 / 91 / 122 s | 62 % | 44 / 65 / 147 s | 79 % |
| | O | 54 / 84 / 161 s | 64 % | 43 / 62 / 102 s | 86 % | 42 / 60 / 76 s | 88 % |
| | **N** | 52 / 81 / 127 s | 64 % | 41 / 59 / 79 s | 90 % | 41 / 60 / 69 s | 88 % |

| Simulated, per run, arrival after 23 s, no failure | 20 s: inserts / requests | 2 min | 12 min |
|---|---|---|---|
| P | 7.8 / 14.8 | 14.6 / 33.4 | 20.6 / 103.8 |
| O | 18.2 / 21.9 | 17.0 / 46.6 | 21.9 / 169.2 |
| **N** | 16.5 / 21.2 | 17.0 / 48.1 | 21.1 / 169.9 |

- **The corrections shorten the slow cases when requests fail,** most of all every 20 s: p90 goes from 79 to 63 s, and the maximum from 161 to 105 s. Without failures they change little.
- **Without failures, N is a little slower than O every 20 s,** because of the first messages only: they are sent while the first edition is inserted, which is now alone. From the fourth message on, its p90 is 33 s, against 39 s for O.
- **Nothing was lost in any case,** also by P and O: the next editions of an author repeat its last two messages. So this simulation does not show what requesting a skipped edition again is worth. Only the tests of the tool do, with messages which no later edition repeats.
- **The cost of N is about that of O:** the corrections add almost no request.

## 2. Setup

- **Two nodes** with FCP, both running and connected for at least an hour: an *author*, which only inserts, and a *subscriber*, which only fetches. Note the number of peers and the bandwidth limit of each one.
- **They must not be peers of each other.** The tool checks it at the start and at the end, and refuses to start otherwise. The check needs full FCP access on both nodes. Without it, check by hand on the pages of the two nodes and add `--peers-checked-by-hand`.
- **One clock:** the tool runs on one machine and measures with its clock. Do not change the clock during a run.
- **No other heavy use** of the two nodes during a run.

The tool uses throwaway SSK keys, made for each run and never written anywhere. Its editions have the real format, in a room named `measurement`. No WoT identity is used. The results hold no key, no address and no wall-clock time.

## 3. Commands

Build the tool, then set the two nodes. There is no default on purpose:

```
./gradlew measureTool
A="--author=HOST:PORT --subscriber=HOST:PORT"
measure() { java -cp 'build/measure/*' freechat.measure.Main "$@"; }
```

Without `--yes-insert-on-the-real-network`, each command below only prints its plan and opens no connection. Run it once like that, compare with the table of section 4, then add the flag.

**Hard limits.** `--max-inserts`, `--max-requests` and `--max-duration` are never exceeded: the run stops instead of starting one more insert or request, retries included. Without them, a run stops at about twice its plan.

**Options of the variants.** Without any, the tool does as the plugin does now. Until the run of 2027-01-02, its options were the opposite: none for P, `--overlap --look-ahead` for O. The commands of past runs below are written with the options of today, and give the same plans as then.

**Control run, N. Not approved yet.** The plugin as it is now, in the streams of the overlap run, to compare with its results in section 8, and in a stream of 12 min, which neither O with the local checks nor the quick retries have had yet:

```
measure latency $A --streams=20s:15x3,2m:8x2,12m:2x4 \
  --max-inserts=130 --max-requests=1000 --max-duration=52m --out=../freechat-results/control
```

| Control run | Planned | Inserts, planned / limit | Requests, planned / limit |
|---|---|---|---|
| N | **31 min, at most 52 min** | **115 / 130** | **671 / 1000** |

It gives 45, 16 and 8 messages. It is made on another day than O, so only a large difference between the two would mean something. What to look at: p90 at most 60 s in the three streams, no loss, the time to the next round after a code 15, the editions found locally during a request, and the number of requests per message.

**Short run, for #5.** Made on 2027-01-01 (section 8); another one needs a new approval. First the pilot, then the two variants at the same time, in two terminals:

```
measure latency $A --streams=20s:4 --no-fixes --no-local-checks \
  --max-inserts=8 --max-requests=60 --max-duration=8m --out=../freechat-results/short-pilot
measure latency $A --streams=20s:15,2m:8,12m:2x4 --no-overlap --no-look-ahead --no-fixes \
  --no-local-checks \
  --max-inserts=54 --max-requests=600 --max-duration=52m --out=../freechat-results/short-p
measure latency $A --streams=20s:15,2m:8,12m:2x4 --no-fixes --no-local-checks \
  --max-inserts=68 --max-requests=940 --max-duration=52m --out=../freechat-results/short-o
```

| Short run | Planned | Inserts, planned / limit | Requests, planned / limit |
|---|---|---|---|
| Pilot, O | 3 min | 7 / 8 | 15 / 60 |
| P | 33 min | 46 / 54 | 279 / 600 |
| O | 32 min | 63 / 68 | 492 / 940 |
| **Total** | **about 40 min, at most 1 h** | **116 / 130** | **786 / 1600** |

It compares the two variants in an active room, with 15 and 8 messages each. It gives only 8 messages after a silence per variant, none after 90 min, and too few for a p99 or for the rate of losses: the criteria of section 6 need the long run below. Messages sent in the last 20 min before a stop may stay "open".

**Local checks.** Since this run, the plugin looks for the next edition in the datastore every 3 to 5 s (section 6 of `protocol.md`), and so does the tool, unless `--no-local-checks` is given. These looks send nothing, and the limits do not count them. To measure the gain, variant P was run with and without them at the same time. Made on 2027-01-01 too (section 8); another run needs a new approval:

```
measure latency $A --streams=20s:15,2m:8,12m:2x4 --no-overlap --no-look-ahead --no-fixes \
  --no-local-checks \
  --max-inserts=54 --max-requests=600 --max-duration=52m --out=../freechat-results/local-off
measure latency $A --streams=20s:15,2m:8,12m:2x4 --no-overlap --no-look-ahead --no-fixes \
  --max-inserts=54 --max-requests=600 --max-duration=52m --out=../freechat-results/local-on
```

**Overlap with local checks.** The plugin as it was, variant P, against variant O with the local checks, at the same time. The streams are those where the insert before delays the messages: 3 authors every 20 s and 2 every 2 min, so 45 and 16 messages for each variant instead of 15 and 8. Made on 2027-01-02 (section 8); another run needs a new approval:

```
measure latency $A --streams=20s:15x3,2m:8x2 --no-overlap --no-look-ahead --no-fixes \
  --max-inserts=60 --max-requests=360 --max-duration=45m --out=../freechat-results/overlap-off
measure latency $A --streams=20s:15x3,2m:8x2 --no-fixes \
  --max-inserts=104 --max-requests=640 --max-duration=45m --out=../freechat-results/overlap-on
```

| Overlap run | Planned | Inserts, planned / limit | Requests, planned / limit |
|---|---|---|---|
| P, with local checks | 22 min | 51 / 60 | 180 / 360 |
| O, with local checks | 20 min | 92 / 104 | 317 / 640 |
| **Total** | **about 22 min, at most 45 min** | **143 / 164** | **497 / 1000** |

The steps below are the long version, **not approved**.

**Step 1, pilot.** A few minutes, to check the setup:

```
measure latency $A --streams=20s:10 --no-overlap --no-look-ahead --no-fixes \
  --out=../freechat-results/pilot-p
measure latency $A --streams=20s:10 --out=../freechat-results/pilot-n
```

**Step 2, latency (#5).** The plugin as it was and as it is now, at the same time, in two terminals, so that both see the same network:

```
measure latency $A --no-overlap --no-look-ahead --no-fixes \
  --out=../freechat-results/latency-p
measure latency $A --out=../freechat-results/latency-n
```

Each one runs these streams together, each author with its own key. The gaps vary at random by up to 50 %, so that the inserts fall anywhere between two requests of the subscriber:

| Gap | Messages | Case |
|---|---|---|
| 20 s | 90 | active conversation |
| 2 min | 60 | slow conversation |
| 15 min | 4 authors × 25 | first message after a silence |
| 90 min | 2 authors × 4 | after a long silence |

**Step 3, load (#6).** One size after the other, never together, with the plugin as it is now:

```
measure load $A --members=10 --out=../freechat-results/load-10
measure load $A --members=20 --out=../freechat-results/load-20
measure load $A --members=30 --out=../freechat-results/load-30
```

Each member sends a message every 5 min on average (`--message-every`), at random times, for 1 h (`--duration`). That is 6 messages per minute in the room with 30 members.

**To stop:** Ctrl-C. The tool removes its requests from both nodes, waits for their confirmation, closes the connections (fred then cancels anything left) and writes the results so far. Blocks which are already inserted stay on the network until they fall out of it.

## 4. Expected cost

Printed by the plan with the seed 1. For the long version. **Estimates, not results.** Without limits of its own, a run stops by itself at about twice these numbers. "At most" is the duration if messages are lost.

| Run | Duration | At most | Inserts | Requests | Inserts per min | Requests per min | Sent for the inserts |
|---|---|---|---|---|---|---|---|
| Pilot, P | 8 min | 44 min | 6 | 15 | 0.8 | 1.9 | under 0.1 MiB |
| Pilot, N | 5 min | 44 min | 12 | 20 | 2.1 | 3.5 | 0.1 MiB |
| Latency, P | 7 h 47 | 8 h 24 | 578 | 3562 | 1.2 | 7.6 | 3.6 MiB |
| Latency, N | 7 h 47 | 8 h 24 | 685 | 6827 | 1.5 | 14.6 | 4.3 MiB |
| Load 10, P | 1 h 03 | 1 h 39 | 198 | 1406 | 3.1 | 22.1 | 1.2 MiB |
| Load 20, P | 1 h 03 | 1 h 39 | 419 | 2815 | 6.6 | 44.3 | 2.6 MiB |
| Load 30, P | 1 h 03 | 1 h 39 | 642 | 4220 | 10.1 | 66.4 | 4.0 MiB |
| Load 10, N | 1 h 01 | 1 h 39 | 224 | 2500 | 3.7 | 40.9 | 1.4 MiB |
| Load 20, N | 1 h 01 | 1 h 39 | 483 | 5029 | 7.9 | 81.9 | 3.0 MiB |
| Load 30, N | 1 h 02 | 1 h 39 | 753 | 7734 | 12.0 | 122.9 | 4.7 MiB |

- **In total:** about 8 h for steps 1 and 2 (a night), then about 3 h 10 for step 3. The loads of P are only there to compare.
- **Sent for the inserts** counts 3 blocks per insert (fred's 2 extra inserts), to the first node of each path only. The traffic of the requests is not estimated.
- **A real room** spreads this load: each node only inserts its own editions, but requests those of all the others.

## 5. Results of a run

In the directory given by `--out`, which must not exist yet:

- `events.csv`: each insert and each request, with its times and its result code. It is written during the run.
- `messages.csv`: each message, with its latency, the edition which brought it, and how long before its insert the last request of the subscriber was.
- `summary.txt`: min, median, mean, p90, p99, max, the share received within 1 min and the losses, per group and per member; the inserts and the requests per minute; the result codes.

Two latencies are given: **from the start of the first insert**, to compare with epic #1, and **from the sending**, which is what the user feels: it adds the random delay of 2 to 8 s and the wait for the previous insert. A message not received 20 min after the start of its first insert is lost, and counts as such in the share within 1 min. If the run stops before those 20 min, it is "open" and is not counted as lost.

The seed (`--seed`) gives the same schedule again. The keys and the network are never the same.

## 6. Decision criteria

**#5, latency from the sending, in each stream:**

- **H1 holds** if p90 is at most 60 s, p99 at most 90 s, and nothing is lost. These thresholds are a proposal for "about 1 min".
- **If only variant O passes** in the streams of 20 s and 2 min: change `Publisher` and `RoomReader` that way, and section 5 of `protocol.md`. Done after the run of 2027-01-02, before the long run: N must now pass.
- **If the streams of 15 and 90 min fail**, as the arithmetic says: either accept about 2 min for the first message after a silence and write it in `protocol.md`, or request more often in idle rooms, at the cost that #6 gives.
- **H3:** if most of the unsuccessful requests end with code 30 instead of 13, requesting more often brings little. Compare the latency of the messages before choosing shorter intervals.

**#6, limit of members present per room:** the largest size for which all of these hold:

- p90 is at most 1.5 times that of the run with 10 members;
- nothing is lost, and the share of failed inserts does not grow;
- the subscriber keeps its schedule: the requests per minute stay within 10 % of the plan, and codes 15 (overload) and 14 (route not found) stay under 5 %.

If 30 members pass, the limit is above 30: go on with `--members=50`, then 100, after a new approval. Do not extrapolate from three points.

## 7. Limits of the method

- One author node carries the inserts of all the members. If the latency grows with the size, it may be this node and not the room: compare the duration of the inserts between the sizes.
- One subscriber, two nodes and one or two days. The epic had the same limit.
- The authors and the reader are written for the tool, with the constants and the edition format of the plugin. They are not `Publisher` and `RoomReader` themselves.
- Editions hold no topic and no list of seen editions, so they are a little smaller than real ones. Each one is a single SSK in both cases.
- In #5, the streams share the two nodes. They stay far below the load of #6.

## 8. Results

### Short run of 2027-01-01 (#5)

The pilot, then the two variants at the same time. The author node had about 30 connected peers and had run for days. The subscriber was a new node with 18 peers, one hour old. Both ran on the same computer, and were not peers of each other. **In total 117 inserts and 613 requests in about 40 min.** Every insert succeeded, and all 66 messages were received.

**Latency from the sending,** what the user feels:

| Variant | Gap | Received | Lost | min | median | mean | p90 | max | within 1 min |
|---|---|---|---|---|---|---|---|---|---|
| P | 20 s | 15 | 0 | 31 s | 64 s | 75 s | 119 s | 128 s | 40 % |
| P | 2 min | 8 | 0 | 15 s | 30 s | 43 s | 91 s | 91 s | 75 % |
| P | 12 min | 8 | 0 | 25 s | 62 s | 74 s | 114 s | 114 s | 38 % |
| O | 20 s | 15 | 0 | 26 s | 54 s | 59 s | 89 s | 114 s | 60 % |
| O | 2 min | 8 | 0 | 33 s | 41 s | 48 s | 84 s | 84 s | 88 % |
| O | 12 min | 8 | 0 | 14 s | 77 s | 81 s | 134 s | 134 s | 25 % |

With 8 or 15 messages, one message is 7 to 13 % of a row: the differences between P and O are only an indication, and p90 is almost the maximum.

**Inserts and requests:**

| Variant | Inserts | Median insert | Requests | Found | Code 13 | Code 30 | Code 15 |
|---|---|---|---|---|---|---|---|
| P | 47 | 66 s | 255 | 47 | 163 | 31 | 13 |
| O | 63 | 56 s | 347 | 62 | 237 | 26 | 19 |

**What it says:**

- **H1 does not hold** in either variant: p90 is 84 to 134 s, above the 60 s of section 6, in every stream.
- **Variant P, active room:** a message waits up to 96 s (median 36 s) for the insert before it. It is received about 32 s after its own insert starts.
- **Variant O gains less than the arithmetic said:** 60 % within 1 min, not 98 %. A request which finds nothing takes about 9 s, not the 2 s of the plan, and each round makes two of them, so the rounds are further apart. In the streams of 2 and 12 min, O was slower than P for 11 of the 16 messages.
- **The edition is often already there.** 34 of the 47 editions found by P, and 42 of the 62 found by O, came in less than 50 ms: they were in the node before the request. fred's ULPR had brought them, and the reader only noticed at its next round. So **a good part of the latency is the wait for the next round, not the network.** How long they had been there was not measured.
- **H2 was not tested:** nothing was lost. All messages but one were first received through the edition which carried them first, so the follow-ups were almost never needed.
- **H3:** 57 of the 602 requests, about 1 in 10, ended with code 30, most of them at once: they did not leave the node. Most of the unsuccessful ones were real requests (code 13).
- **Code 15** (overload) ended 5 % of the requests, after about 24 s. It happens even at this low load: to watch in #6.

**Done since:** the plugin looks for the next edition in the local datastore only, every 3 to 5 s between two normal rounds. It sends nothing on the network. The next run measures what it gains.

### Local checks, 2027-01-01 (#5)

Variant P without and with the local checks, at the same time, in the evening of the same day. Same two nodes and same seed: the author node had about 40 connected peers, the subscriber 16, one hour after it started again. They were not peers of each other. **In total 91 inserts and 447 requests in 33 min.** Every insert succeeded, and all 62 messages were received.

**Latency from the sending,** what the user feels:

| Local checks | Gap | Received | Lost | min | median | mean | p90 | max | within 1 min |
|---|---|---|---|---|---|---|---|---|---|
| without | 20 s | 15 | 0 | 21 s | 57 s | 67 s | 115 s | 130 s | 53 % |
| without | 2 min | 8 | 0 | 17 s | 27 s | 70 s | 238 s | 238 s | 50 % |
| without | 12 min | 8 | 0 | 48 s | 95 s | 101 s | 209 s | 209 s | 25 % |
| with | 20 s | 15 | 0 | 25 s | 92 s | 93 s | 152 s | 154 s | 20 % |
| with | 2 min | 8 | 0 | 17 s | 32 s | 49 s | 100 s | 100 s | 75 % |
| with | 12 min | 8 | 0 | 16 s | 26 s | 27 s | 46 s | 46 s | 100 % |

**From the start of the insert of an edition to its reception,** the only part which the local checks can change. All editions, with those which carry no new message:

| Local checks | Editions | median | mean | p90 | max |
|---|---|---|---|---|---|
| without | 44 | 32 s | 50 s | 109 s | 201 s |
| with | 46 | 23 s | 26 s | 41 s | 123 s |

**Inserts and requests:**

| Local checks | Inserts | Median insert | Requests | Found by a request | Found by a local check | Code 13 | Code 30 | Code 15 |
|---|---|---|---|---|---|---|---|---|
| without | 45 | 58 s | 236 | 44 | 0 | 133 | 49 | 10 |
| with | 46 | 55 s | 211 | 14 | 32 | 148 | 42 | 6 |

**What it says:**

- **After a silence, the gain is large.** In the streams of 12 min, the median goes from 95 to 26 s, and each of the 8 messages came sooner with the local checks. The 32 editions found locally are 70 % of all: the share which was already in the node when requested in the first run.
- **In an active room, no gain was seen.** From the insert to the reception, the median of the messages is 27 s without and 23 s with the local checks, and the means are the same (38 and 39 s). The rounds are already close together there, and no local check runs during a request, which was 30 to 40 % of the time.
- **The stream of 20 s was slower with the local checks, but not because of them.** Its messages waited longer for the insert before them (median 55 s against 18 s), because these inserts happened to last longer: one took 151 s. The local checks are on the side of the reader and cannot change that. The 15 messages travel in only 5 or 6 editions, so one slow insert weighs much.
- **H1 still does not hold:** p90 is under 60 s only after a silence. **In an active room, what remains is mostly the wait for the previous insert.**
- **No more requests** with the local checks: 211 against 236.
- **H3:** 91 of the 447 requests, 1 in 5, ended with code 30, twice the share of the first run.
- **H2 was not tested** again: nothing was lost, and no message needed a later edition.

**Next question:** overlapping inserts, now that the local checks are there. Variant O removed this wait in the first run, but lost it again in slower rounds. With local checks for N and N+1, it might keep the gain. The next run measures it.

### Overlap with local checks, 2027-01-02 (#5)

Variant P, which was the plugin that day, and variant O, both with the local checks, at the same time, in the night. Same two nodes: the author node had 35 to 43 connected peers, the subscriber 15, one hour after it started again. They were not peers of each other. **In total 146 inserts and 380 requests in 21 min.** Every insert succeeded, and all 122 messages were received.

**Latency from the sending,** what the user feels:

| Variant | Gap | Received | Lost | min | median | mean | p90 | max | within 1 min |
|---|---|---|---|---|---|---|---|---|---|
| P | 20 s | 45 | 0 | 17 s | 63 s | 68 s | 110 s | 133 s | 44 % |
| P | 2 min | 16 | 0 | 17 s | 38 s | 41 s | 65 s | 85 s | 81 % |
| O | 20 s | 45 | 0 | 14 s | 34 s | 39 s | 64 s | 112 s | 87 % |
| O | 2 min | 16 | 0 | 19 s | 34 s | 35 s | 49 s | 53 s | 100 % |

**Inserts and requests:**

| Variant | Inserts | Median insert | Requests | Found by a request | Found by a local check | Code 13 | Code 30 | Code 15 |
|---|---|---|---|---|---|---|---|---|
| P | 54 | 46 s | 151 | 23 | 31 | 103 | 18 | 7 |
| O | 92 | 52 s | 229 | 44 | 40 | 124 | 43 | 16 |

**What it says:**

- **In an active room, the overlap nearly halves the latency:** the median goes from 63 to 34 s, and 35 of the 45 messages came sooner. The wait for the insert before disappears (median 36 s, then 3 s). From the insert to the reception, O is a little slower (30 s against 21 s): its editions follow each other faster than the rounds of the reader.
- **With a message every 2 min, the gain is small:** the medians are close (38 and 34 s), but the slowest messages improve.
- **H1 holds every 2 min, and nearly every 20 s:** there, p90 is 64 s and the maximum 112 s, for 60 and 90 s in section 6.
- **The 6 messages above 1 min** are all from the first 3 min of two authors, and have two causes:
  - a request ended with code 15 (overload) while the room was idle: the reader waited for the next idle round, 1 min 45 s later;
  - a request lasted 59 s, and no local check runs during a request.
- **The cost:** in the streams of 20 s, O made 58 inserts against 24 (2.4 times) and 143 requests against 81 (1.8 times). **To weigh in #6.**
- **The repeated messages were useful** for the first time: 6 of the 61 messages of O were first received through a later edition than their own, and none of P.

With 45 messages from 3 authors over about 5 min, this is one night and two nodes: enough to see a gain of this size, not to fix a p99.

**What the plugin needed** to take variant O. All three are in the plugin now (variant N, section 1), simulated but **not measured**:

1. a skipped edition must be requested again in later rounds, not once only: otherwise a message which no later edition repeats is lost if its edition comes late;
2. a request which ends with code 15 should be tried again soon, also in an idle room;
3. local checks for the other edition while a request runs.

### Long runs

*Not measured yet.*

| Run | Date | Peers (author / subscriber) | End |
|---|---|---|---|
| Latency, P | | | |
| Latency, N | | | |
| Load 10 | | | |
| Load 20 | | | |
| Load 30 | | | |

**Latency from the sending (#5)**

| Variant | Gap | Received | Lost | min | median | mean | p90 | p99 | max | within 1 min |
|---|---|---|---|---|---|---|---|---|---|---|
| P | 20 s | | | | | | | | | |
| P | 2 min | | | | | | | | | |
| P | 15 min | | | | | | | | | |
| P | 90 min | | | | | | | | | |
| N | 20 s | | | | | | | | | |
| N | 2 min | | | | | | | | | |
| N | 15 min | | | | | | | | | |
| N | 90 min | | | | | | | | | |

**Load (#6)**

| Members | Inserts per min | Requests per min | Failed inserts | Codes 13 / 30 / 14 / 15 | Received | Lost | median | p90 | max | Slowest member (median) |
|---|---|---|---|---|---|---|---|---|---|---|
| 10 | | | | | | | | | | |
| 20 | | | | | | | | | | |
| 30 | | | | | | | | | | |

**Decisions:** the local checks stay. Variant O is worth it with them, not without them. The plugin took it, with the limits and the three corrections of variant N. Whether to make the control run is open.
