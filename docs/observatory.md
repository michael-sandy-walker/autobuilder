# The Observatory -- functional documentation

The Observatory is a local web page for the people developing Autobuilder. You use it to:
- review the decisions Autobuilder takes about itself,
- hand it something you noticed,
- ask a Claude session for a recommendation,
- follow Autobuilder's roadmap, its code changes and its test reports,
- watch a run while it is going.

This document says what you can do with it and what happens when you do. Setup and server details are in the
Observatory's own README (`observatory/README.md`). What Autobuilder does with your reviews is described in
[technical.md](technical.md), section 18. Running Autobuilder on a project of your own is in
[functional.md](functional.md).

Contents: 1 opening it -- 2 reviewing what Autobuilder decided on its own -- 3 asking -- 4 following development --
5 following a live run -- 6 when something looks wrong.

---

## 1. Opening it

Start it from the Autobuilder checkout and keep the terminal open:

```bash
python3 observatory/server.py        # then open http://127.0.0.1:8090
```

It needs Python 3.10 or later and no extra packages. It answers only on this machine. It reads Autobuilder's
repository directly, so most of it works with nothing else running:
- the home screen on port 8080 is needed for the start state,
- a run on port 8081 is needed for the live run view.

The page refreshes every five seconds. A refresh that brings nothing new leaves the page alone. While you are typing
in a form or have text selected, the refresh waits, so nothing you are doing is lost. "Refresh now" fetches at once.
"Export live snapshot" downloads everything the page currently shows as one JSON file.

**What it changes.** Looking never changes anything. The Observatory writes in three places only, all in "Own
decisions":
- a review you append beside one of Autobuilder's decisions,
- a finding you hand to Autobuilder,
- a nudge asking a Claude session for a recommendation.

A review is then carried out by Autobuilder on its roadmap (section 2.3). A finding is investigated by Autobuilder
with its model. Nothing is ever erased: every record only grows.

---

## 2. Reviewing what Autobuilder decided on its own

After each run Autobuilder looks at its own part in what happened. It writes drafts of what was missing or wrong in
Autobuilder, checks them, and acts on its own roadmap: it files a ticket, adds evidence to an existing one, or leaves
a draft as a proposal. It also works on some tickets by itself, and decides whether to close them. None of this waits
for you. Every such decision is recorded with its reasons, so it can be reviewed afterwards. "Own decisions" is where
you do that.

### 2.1 How a decision is named

A decision is named by what Autobuilder did, followed by its reference:

> Autobuilder added run evidence to T1-GX · T1-GX#14, 2026-11-25_12-49-58

The reference has two parts, so you can find the decision by either one:
- **The id**, `T1-GX#14`: Autobuilder's fourteenth recorded decision about T1-GX. A decision drafted from a run is
  named after that run instead, for example `2026-11-25_13-15-52#4`.
- **The time**, local, to the second.

The id never changes. The numbers in the walkthrough table (1, 2, 3, ...) are different: they are positions in the
current list of open topics, and they shift as topics are reviewed.

### 2.2 Walking the open topics

An open topic is a decision nobody has reviewed yet. The walkthrough shows all of them in one table, oldest first,
each with a Claude session's recommendation if one has been written. Click a row to open that topic below the table.
An opened topic shows:
- what it is about, and what Autobuilder decided;
- **Why**: Autobuilder's own reasons;
- **What it read**: the source lines its reasons rest on, each marked "holds" or "NOT FOUND", and the objections of
  the check it ran on itself;
- **the recommendation**, if a session wrote one: AGREE, DISAGREE or QUESTION, by whom, and why.

For each topic you can:
- **Confirm the recommendation.** The review is recorded as "operator, accepting <session>'s recommendation". That
  way the record shows it was the session's reading that you approved, not a reading of your own.
- **Decide yourself.** Choose AGREE, DISAGREE or QUESTION and give your reason. If you leave the recommendation's
  verdict and reason unchanged, it is still recorded as accepting it. If you change either, it is recorded as yours.
- **Skip** it, or go back with **Previous**. A skipped topic stays open.
- **Ask Autobuilder about it** (section 3.1), or, when it has no recommendation yet, **ask a Claude session for one**
  (section 3.2).

"Confirm all" appends every recommendation in the table at once, each recorded as accepted from its session. It asks
before it starts, and stops at the first one that is refused.

**What each verdict makes Autobuilder do.** The form says it beside each topic, since it depends on the kind of
decision:

| You review | AGREE or QUESTION | DISAGREE |
|---|---|---|
| a ticket Autobuilder filed | added to the ticket as a note | the ticket is retracted |
| a ticket Autobuilder closed | added to the ticket as a note | the ticket is re-opened, with your reason |
| a note Autobuilder added to a ticket | added to the ticket as a note | the note is withdrawn |
| anything else it did to a ticket (for example choosing it to work on by itself) | added to the ticket as a note | recorded; a Claude session acts on it |
| a draft its check kept, and what was made of it | added as a note to each open ticket your reason names | what was made of the draft is retracted |
| a draft its check dropped | it stays dropped; added as a note to each open ticket your reason names | Autobuilder acts on the draft after all |
| a draft it looked into and left as a proposal | it stays unfiled; added as a note to each open ticket your reason names | the draft is looked into again, with your reason |
| a decision of an archived run | recorded only (the run's project state is gone) | recorded only |

Word a recommendation, and your own reason, by its effect. For example, an AGREE on a draft Autobuilder did not keep
files nothing. If you think the draft should become a ticket, that is a DISAGREE. If the draft's observation belongs
to a ticket that is already open, name that ticket in the reason: the review is then added to it as a note. A reason
that names no open ticket writes nothing to the roadmap.

On a draft, the verdict judges Autobuilder's check: AGREE means the check was right to keep the draft (or to drop it),
DISAGREE that it was wrong. The view's first lines count how often the check was right, by the day of the review and
in all (`scripts/review_decisions.py --agreement`); an UNCHECKED draft is counted apart.

### 2.3 Seeing a review carried out

When you append a review, Autobuilder carries it out at once. The Observatory starts it in the background, and it
usually takes a few seconds. The note after your click says which of three things happened:
- "Autobuilder is carrying it out now",
- "... once the run or the follow-up ahead of it has ended" (it waits while a run is live, or while a finding of
  yours is still being looked into; it then starts by itself),
- why it is not carried out (a review of an archived run).

"Your reviews carried out on the roadmap" lists the recent passes, newest first. Each line gives the time, the state
(running, done or failed) and the tickets it touched. Click a line to see, for every review the pass carried out:
- what Autobuilder did, for example "noted the review's agreement on T4-FD" or "withdrew its note on T1-GX (the
  review disagreed)";
- the review: verdict, reviewer, time and reason;
- the decision that review was about;
- the exact lines written to the roadmap.

Several confirmations in a row are often carried out by one pass. Passes that found nothing left to do are not listed.

### 2.4 The history

Below the walkthrough, every reviewed decision is listed with its reviews beside it. "The decision in full" opens the
same parts as an open topic: about, decided, why, what it read (only when it read anything), and the recommendation.
The recommendation stays visible even after you confirmed or changed it.

Some entries are marked "carries out your review of: ...". These are the steps Autobuilder took to carry out a review.
They read nothing themselves, so they show the decision they carried out, in full, beneath their own short entry.
They need no review of their own, since reviewing them would start a chain.

**Revising a review.** "Revise this review" inside a reviewed entry appends a correction. The earlier review stays in
the record; the newer one is the one that counts, and Autobuilder carries it out like any other. One limit: a
DISAGREE that Autobuilder already acted on (a retraction, for example) is not undone by a later AGREE. The form says
so, and a session restores such a ticket by hand.

---

## 3. Asking

### 3.1 Handing Autobuilder a finding

"Ask Autobuilder to look into something" takes what you noticed, in your own words. It can be about a topic ("Ask
Autobuilder about this" on any decision fills that in) or about nothing in particular. Autobuilder looks for where in
its code the behaviour comes from and why. Then it does one of three things:
- files a ticket,
- adds a note to an existing ticket,
- leaves it a proposal, if it cannot pin it down.

What it decided becomes a new open topic, which you can review like any other. "Recent requests" shows each request's
progress and Autobuilder's one-line answer. One request runs at a time, never while a run is live, and not while a
review is being carried out.

A finding should describe something observed: what happened, where you saw it. A plain question ("does it work
now?") gives Autobuilder nothing to trace, and it will leave it a proposal.

### 3.2 Asking a Claude session for a recommendation

An open topic without a recommendation has the button "Ask a Claude session to recommend". You can add a note, which
is passed on as your words. The table offers the same for all such topics at once.

The nudge carries only the topic's reference. The session reads the decision and its sources itself, and writes a
recommendation, which then appears beside the topic for you to confirm or change. A session only recommends. It never
confirms or reviews in your place.

Beside the button the page says whether a Claude session is watching right now:
- **"A Claude session is watching"**: a session in this project is running and checks every few seconds. The
  recommendation usually appears within a minute or two, depending on how much the session has to read.
- **"No Claude session is watching right now"**: the nudge waits. The next Claude session started in this project is
  shown the waiting nudges first and answers them before anything else.

While a nudge is waiting, the topic says when you asked. A nudge counts as answered once a recommendation for that
decision is written after it.

---

## 4. Following development

- **Overview**: the branch and its latest commit, counts of open, in-progress and deferred tickets, uncommitted
  files, recent commits, and the working-principles documents.
- **Roadmap**: Autobuilder's development roadmap by tier, with how many tickets in each are open, built, declined,
  retracted and so on. These outcomes are kept apart; "closed" is never one bucket.
- **Tickets**: search by id or title, and filter by status, tier and who filed it. "Filed by Autobuilder" shows the
  tickets it filed itself; "from your finding" shows those it filed from something you handed it. Opening a ticket
  shows its full text and line in the roadmap. If Autobuilder worked on it by itself, the ticket also shows each
  attempt: why it was chosen, the run, the evidence and the outcome. Every decision recorded against the ticket is
  listed too, with its reviews.
- **Agent roles**: the five roles inside a run, their source files and prompt contracts, and tickets that mention them.
- **Changes**: uncommitted changes in the checkout, including other sessions' work, and recent commits with the
  tickets their titles name.
- **Merge workbench**: unresolved git conflicts, and review packets for loop-built solutions proposed for Autobuilder.
- **Decision history**: the recorded design and process documents, and the commits that followed.
- **Evaluations**: the test reports saved on disk. They may come from different test runs, so they are not proof
  that the current code passes.
- **Signals**: a few counts derived from the roadmap and the checkout, with the related design notes.

"Read record" opens a document in place. Only an allowed list of design and process documents can be opened.

---

## 5. Following a live run

"Target run" shows the run that is going right now, on port 8081: the cycle, the score, how many changes were merged,
open input conflicts, the subgoal being worked on, the goal, and the latest events. Without a live run it says the
source is unavailable. Following a run in detail is described in [functional.md](functional.md), section 5.

---

## 6. When something looks wrong

- **"Data unavailable" or "partial data".** "Sources for this view", at the top of each view, lists each source the
  view reads and whether it answered. A run's sources are unavailable whenever no run is live; that is normal. If a
  view that needs no run shows nothing, check that the server is still running in its terminal.
- **The page looks old after an update.** Reload the page. The page itself is never cached, but a change to the
  server needs the server restarted.
- **A pass failed.** Open it in "Your reviews carried out on the roadmap": the last line of its output is shown.
  Usually the jar is missing or outdated: Autobuilder's jar has to be built (`mvn package`) for reviews to be carried
  out. A failed pass leaves the review recorded; the next review or run carries it out.
- **A review is refused.** The note says why: the decision is unknown, a reason is missing, or it was reviewed
  already. In that last case, use "Revise this review" instead.
- **Nobody answers a nudge.** Check what the page says beside the button. With no Claude session open, the nudge
  waits for the next one.
