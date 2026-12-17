package com.walpro.autobuilder.core.stuck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.run.StuckObservation;
import com.walpro.autobuilder.run.StuckPriors;
/**
 * T4-DY slice B: the one home every stuck detector reports to, and its memory of what was asked.
 *
 * <p>Keyed by signature. For each: how often it happened, which question is next, every question
 * asked with the authority that answered and the cycle the answer was delivered in, and whether the
 * signature came back AFTER a delivery. A recurrence after a delivered answer means that answer was
 * not the missing fact, so the entry moves to the NEXT question -- never the same move again. With no
 * question left, the entry asks the operator (a diagnosis request) and stays there.
 *
 * <p>Deterministic and Spring-free; {@link StuckLayer} wires it to the loop.
 */
public final class StuckLedger {

    /** Where an entry stands. */
    public enum Status {
        /** Seen, but not yet often enough to be a repetition of a repetition. */
        WATCHING,
        /** A question is due at the next evolution prompt. */
        PENDING,
        /** An answer was delivered and the signature has not come back since. */
        DELIVERED,
        /** A build succeeded after the delivery with the signature not recurring: ended by the delivered fact. */
        ENDED,
        /** No question left that an authority here could answer: handed to the operator. */
        UNANSWERED
    }

    /** One question asked, as recorded. */
    public record Question(int rung, String question, String authority, String answer, String cycleAsked,
                           String deliveredToSubGoal) {
    }

    /** T4-EU: two CLOSURE_REFUSAL signatures whose counted sightings alternate in at least four runs. */
    public record AlternatingPair(String first, String second, List<String> firstCycles, List<String> secondCycles) {
    }

    /** One sighting of a signature, in the order the ledger counted it. */
    private record Sighting(long seq, String signature, String cycleId) {
    }

    /** What the ledger holds for one signature. */
    public static final class Entry {
        final StuckObservation.Source source;
        final String signature;
        List<String> detail = List.of();
        String subGoalId;
        int occurrences;
        String firstCycle;
        String lastCycle;
        int rung;
        Status status = Status.WATCHING;
        final List<Question> asked = new ArrayList<>();
        int recurrencesAfterDelivery;
        String deliveredCycle;
        String endedCycle;
        boolean diagnosisRequested;
        /** T4-EU: the run was paused on this entry -- it came back with no question left. */
        String pausedCycle;
        /**
         * T6-T: the delivered answer found no room in the prompt it was due in, so the model has not read it.
         * A failure that comes back meanwhile says nothing about the answer and does not move to the next question.
         */
        boolean withheld;
        /** Observation sequence at the last count and at the last delivery, so a recurrence in the delivery's own cycle is seen. */
        long lastObservedSeq;
        long deliveredSeq;
        /** T4-CT: what earlier runs of this task recorded for the signature; NONE when nothing. */
        StuckPriors.Prior prior = StuckPriors.Prior.NONE;
        /** T4-EU: every counted sighting of this signature, oldest first. */
        final List<Sighting> sightings = new ArrayList<>();

        Entry(StuckObservation.Source source, String signature) {
            this.source = source;
            this.signature = signature;
        }

        public StuckObservation.Source source() { return source; }
        public String signature() { return signature; }
        public List<String> detail() { return detail; }
        public String subGoalId() { return subGoalId; }
        public int occurrences() { return occurrences; }
        public String firstCycle() { return firstCycle; }
        public String lastCycle() { return lastCycle; }
        public int rung() { return rung; }
        public Status status() { return status; }
        public List<Question> asked() { return List.copyOf(asked); }
        public int recurrencesAfterDelivery() { return recurrencesAfterDelivery; }
        public String deliveredCycle() { return deliveredCycle; }
        public String endedCycle() { return endedCycle; }
        public boolean diagnosisRequested() { return diagnosisRequested; }
        public boolean withheld() { return withheld; }
        public StuckPriors.Prior prior() { return prior; }

        /** T4-EU: the cycle id of each sighting the ledger counted, oldest first. */
        public List<String> cycles() {
            List<String> out = new ArrayList<>(sightings.size());
            for (Sighting s : sightings) out.add(s.cycleId());
            // Null-safe (port review, 2026-11-17): observe() accepts a sighting without a cycle id; List.copyOf would throw.
            return Collections.unmodifiableList(out);
        }

        /** The last answer delivered, or null. */
        public String deliveredAnswer() {
            for (int i = asked.size() - 1; i >= 0; i--) {
                if (asked.get(i).answer() != null) return asked.get(i).answer();
            }
            return null;
        }
    }

    /** What one observation changed, for the caller to report. */
    public enum Change {
        NONE, COUNTED, NOW_PENDING, RECURRED_AFTER_DELIVERY,
        /** T4-EU: it came back after the operator was asked -- no question is left to ask of it. */
        RECURRED_AFTER_REQUEST
    }

    /**
     * The count at which an observation becomes a question. Three for the repeated ones -- the
     * smallest count that is a repetition of a repetition, as GrindDetector always used; one for the
     * brakes, which only report once their own window is already spent.
     *
     * <p>Why not {@link Recurrence}'s ratios (user decision 2026-09-30): its span clause fits a failure that
     * persists by itself, as a failing test set or a boot defect does. A build error, a refused write or a
     * refused closure belongs to one attempt and recurs only when a new attempt makes it, so it accumulates
     * by attempts, not time; replayed over 27 archived build notices, the ratio rule would have delayed or
     * withheld 20 of them ({@code scripts/build_grind_ratio_replay.py}).
     */
    public static int noticeAt(StuckObservation.Source source) {
        return switch (source) {
            case BUILD, PROTECTED_WRITE, CLOSURE_REFUSAL, REFUSED_ANSWER -> 3;
            // TEST_FAILURES, BOOT and VETO arrive only once their gate has judged them persistent, by ratios over the run.
            case FLAT_ROOT, EXHAUSTION, TEST_FAILURES, BOOT, VETO -> 1;
        };
    }

    /**
     * T4-CT: the count for this entry. A signature earlier runs of the same task already noticed is a
     * repetition across runs, so its first sighting in this run is the question's occasion.
     */
    static int noticeAt(Entry e) {
        return e.prior.seenBefore() ? 1 : noticeAt(e.source);
    }

    /** Whether the ledger has seen this signature from this source. */
    public synchronized boolean has(StuckObservation.Source source, String signature) {
        return entries.containsKey(key(source, signature));
    }

    /**
     * T4-CT: starts the entry for a signature from what earlier runs of the task recorded, before its first
     * observation here: the first question asked is the one that ended it there (when that question exists
     * for its source). An entry already seen is left as it is.
     */
    public synchronized void prime(StuckObservation.Source source, String signature, StuckPriors.Prior prior) {
        if (source == null || signature == null || prior == null || !prior.seenBefore()) return;
        if (entries.containsKey(key(source, signature))) return;
        Entry e = new Entry(source, signature);
        e.prior = prior;
        if (prior.endingRung() != null && prior.endingRung() < StuckDiagnosis.questionsFor(source)) {
            e.rung = prior.endingRung();
        }
        entries.put(key(source, signature), e);
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private long seq;

    private static String key(StuckObservation.Source source, String signature) {
        return source + "|" + signature;
    }

    /** Records one observation; counted at most once per cycle unless an answer was delivered in between. */
    public synchronized Change observe(StuckObservation o) {
        if (o == null || o.source() == null || o.signature() == null || o.signature().isBlank()) return Change.NONE;
        Entry e = entries.computeIfAbsent(key(o.source(), o.signature()), k -> new Entry(o.source(), o.signature()));
        if (!o.detail().isEmpty()) e.detail = o.detail();
        if (o.subGoalId() != null) e.subGoalId = o.subGoalId();
        boolean sameCycle = o.cycleId() != null && o.cycleId().equals(e.lastCycle);
        if (sameCycle && e.deliveredSeq <= e.lastObservedSeq) return Change.NONE;
        e.occurrences++;
        e.lastObservedSeq = ++seq;
        if (e.firstCycle == null) e.firstCycle = o.cycleId();
        e.lastCycle = o.cycleId();
        e.sightings.add(new Sighting(e.lastObservedSeq, o.signature(), o.cycleId()));
        switch (e.status) {
            case WATCHING -> {
                if (e.occurrences >= noticeAt(e)) {
                    e.status = Status.PENDING;
                    return Change.NOW_PENDING;
                }
            }
            case DELIVERED, ENDED -> {
                // An answer nobody was shown cannot have failed: it stays due, at the same question.
                if (e.status == Status.DELIVERED && e.withheld) return Change.COUNTED;
                e.recurrencesAfterDelivery++;
                if (e.status == Status.ENDED && lastAnsweredRung(e) >= 0) {
                    // T6-T: an answer that ENDED the failure was right; the failure made anew is the same mistake
                    // made again, and it is given the same answer -- not the next question, which is for an answer
                    // that did not help. Ladder-grind, three runs of three (2026-10-13): a call a library type
                    // does not declare was answered at minute 2 and corrected; when it was written again some
                    // fifty minutes later the entry stood two questions further on, both without an answer for
                    // a library type, and the fact that had worked was not said again.
                    e.rung = lastAnsweredRung(e);
                } else if (!StuckDiagnosis.repeats(e.source)) {
                    // A question that repeats is asked again at the same place: it has more than one thing to say.
                    e.rung++;
                }
                e.status = Status.PENDING;
                e.endedCycle = null;
                return Change.RECURRED_AFTER_DELIVERY;
            }
            case UNANSWERED -> {
                return Change.RECURRED_AFTER_REQUEST;
            }
            default -> {
            }
        }
        return Change.COUNTED;
    }

    private static int lastAnsweredRung(Entry e) {
        for (int i = e.asked.size() - 1; i >= 0; i--) {
            if (e.asked.get(i).answer() != null) return e.asked.get(i).rung();
        }
        return -1;
    }

    /**
     * T6-T, the user's "a register of corrected method names" (2026-10-13): the build failures of this run that
     * were about a NAME the code does not declare, were answered with what it does declare, and ended -- most
     * recently answered first. What the loop already put right once, kept where the next prompt can say it
     * before the name is written again.
     */
    public synchronized List<Entry> corrected() {
        List<Entry> out = new ArrayList<>(entries.values().stream()
                .filter(e -> e.source == StuckObservation.Source.BUILD && e.status == Status.ENDED)
                .filter(e -> e.asked.stream().anyMatch(q -> q.rung() == 0 && q.answer() != null)).toList());
        out.sort((a, b) -> Long.compare(b.deliveredSeq, a.deliveredSeq));
        return out;
    }

    /** Entries with a question due, oldest first. */
    public synchronized List<Entry> pending() {
        return entries.values().stream().filter(e -> e.status == Status.PENDING).toList();
    }

    /**
     * T6-T: whether the entry's standing answer was left out of the prompt it was due in. Ladder-grind run
     * 2026-10-10_19-22-18 left four answers out for want of room -- one for the very test that kept failing --
     * and counted each delivered: the next recurrence moved on to the next question, past a fact the model had
     * never read.
     */
    public synchronized void withheld(Entry e, boolean withheld) {
        if (e != null) e.withheld = withheld;
    }

    /** Entries whose delivered answer still stands, most recently delivered first. */
    public synchronized List<Entry> delivered() {
        List<Entry> out = new ArrayList<>(entries.values().stream()
                .filter(e -> e.status == Status.DELIVERED || standsUnanswered(e)).toList());
        out.sort((a, b) -> Long.compare(b.deliveredSeq, a.deliveredSeq));
        return out;
    }

    /**
     * Records the answer to an entry's current question. Answered: delivered. Not answered: the next
     * question becomes current -- and past the last one the entry is UNANSWERED. Returns true when the
     * operator must now be asked (no question left, or the answer itself needs the operator).
     */
    public synchronized boolean recordAsked(Entry e, StuckDiagnosis.Asked asked, String cycleId, String subGoalId) {
        e.asked.add(new Question(e.rung, asked.question(), asked.authority(), asked.answered() ? asked.answer() : null,
                cycleId, asked.answered() ? subGoalId : null));
        if (asked.answered()) {
            e.status = Status.DELIVERED;
            e.withheld = false;
            e.deliveredCycle = cycleId;
            e.deliveredSeq = ++seq;
            if (asked.needsOperator() && !e.diagnosisRequested) {
                e.diagnosisRequested = true;
                return true;
            }
            return false;
        }
        e.rung++;
        return noQuestionLeft(e);
    }

    /**
     * T6-T: an answer about the TREE (a build, the tests) whose failure came back after it and has no question
     * left still stands: it is the last fact read about a failure that is still there. Ladder-rows run
     * 2026-10-05_22-14-30: a trace showed the gate never called the class the failing test needed; the failure
     * recurred, no second question existed, and from then on no prompt carried the trace -- the model spent its
     * last 26 minutes on another class. It ends with the build or the suite, like a delivered one.
     */
    private static boolean standsUnanswered(Entry e) {
        return e.status == Status.UNANSWERED && e.deliveredAnswer() != null
                && (e.source == StuckObservation.Source.BUILD || e.source == StuckObservation.Source.TEST_FAILURES);
    }

    /** T4-EU: records the cycle the run was last paused on this entry. */
    public synchronized void paused(Entry e, String cycleId) {
        if (e != null) e.pausedCycle = cycleId == null ? "" : cycleId;
    }

    /** Marks an entry whose source has no question at its rung as handed to the operator; true the first time. */
    public synchronized boolean noQuestionLeft(Entry e) {
        if (e.rung < StuckDiagnosis.questionsFor(e.source)) return false;
        e.status = Status.UNANSWERED;
        if (e.diagnosisRequested) return false;
        e.diagnosisRequested = true;
        return true;
    }

    /**
     * A build succeeded: every delivered build signature has ended -- by the delivered fact, since it
     * did not come back after it -- and a build signature still waiting for its question is no longer
     * failing, so it goes back to watching rather than being answered late. Returns the entries ended.
     */
    public synchronized List<Entry> buildSucceeded(String cycleId) {
        List<Entry> ended = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.source != StuckObservation.Source.BUILD) continue;
            if (e.status == Status.DELIVERED || standsUnanswered(e)) {
                e.status = Status.ENDED;
                e.endedCycle = cycleId;
                ended.add(e);
            } else if (e.status == Status.PENDING) {
                e.status = Status.WATCHING;
            }
        }
        return ended;
    }

    /**
     * The test suite passed: every delivered TEST_FAILURES answer has ended -- the tests it was about pass now --
     * and one still waiting for its question goes back to watching. Returns the entries ended.
     */
    public synchronized List<Entry> testsPassed(String cycleId) {
        List<Entry> ended = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.source != StuckObservation.Source.TEST_FAILURES) continue;
            if (e.status == Status.DELIVERED || standsUnanswered(e)) {
                e.status = Status.ENDED;
                e.endedCycle = cycleId;
                ended.add(e);
            } else if (e.status == Status.PENDING) {
                e.status = Status.WATCHING;
            }
        }
        return ended;
    }

    /** Every entry, in first-seen order. */
    public synchronized List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    /**
     * T4-EU: the CLOSURE_REFUSAL signatures whose counted sightings, merged in the order the ledger counted
     * them, form at least four runs (A, B, A, B ...). Each pair is named once, ordered by the first sighting
     * of first, then of second.
     */
    public synchronized List<AlternatingPair> alternatingPairs() {
        List<Entry> closureEntries = entries.values().stream()
                .filter(e -> e.source == StuckObservation.Source.CLOSURE_REFUSAL)
                .filter(e -> !e.sightings.isEmpty())
                .toList();

        List<AlternatingPair> pairs = new ArrayList<>();
        for (int i = 0; i < closureEntries.size(); i++) {
            for (int j = i + 1; j < closureEntries.size(); j++) {
                Entry a = closureEntries.get(i);
                Entry b = closureEntries.get(j);
                AlternatingPair pair = tryPair(a, b);
                if (pair != null) pairs.add(pair);
            }
        }
        pairs.sort((p1, p2) -> {
            Entry e1a = findEntry(p1.first());
            Entry e1b = findEntry(p1.second());
            Entry e2a = findEntry(p2.first());
            Entry e2b = findEntry(p2.second());
            if (e1a == null || e2a == null) return 0;
            int cmp = Long.compare(e1a.sightings.get(0).seq(), e2a.sightings.get(0).seq());
            if (cmp != 0) return cmp;
            if (e1b == null || e2b == null) return 0;
            return Long.compare(e1b.sightings.get(0).seq(), e2b.sightings.get(0).seq());
        });
        return List.copyOf(pairs);
    }

    private Entry findEntry(String signature) {
        for (Entry e : entries.values()) {
            if (e.signature.equals(signature) && e.source == StuckObservation.Source.CLOSURE_REFUSAL) {
                return e;
            }
        }
        return null;
    }

    private static AlternatingPair tryPair(Entry a, Entry b) {
        List<Sighting> merged = new ArrayList<>(a.sightings.size() + b.sightings.size());
        merged.addAll(a.sightings);
        merged.addAll(b.sightings);
        merged.sort((s1, s2) -> Long.compare(s1.seq(), s2.seq()));

        int runs = 1;
        for (int i = 1; i < merged.size(); i++) {
            if (!merged.get(i).signature().equals(merged.get(i - 1).signature())) {
                runs++;
            }
        }
        if (runs < 4) return null;

        List<String> firstCycles = new ArrayList<>();
        List<String> secondCycles = new ArrayList<>();
        for (Sighting s : merged) {
            if (s.signature().equals(a.signature)) {
                firstCycles.add(s.cycleId());
            } else {
                secondCycles.add(s.cycleId());
            }
        }
        return new AlternatingPair(a.signature, b.signature, List.copyOf(firstCycles), List.copyOf(secondCycles));
    }

    /** The ledger as plain data, for the run's ledger file. */
    public synchronized List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (e.status == Status.WATCHING && e.asked.isEmpty()) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", e.source.name());
            m.put("signature", e.signature);
            m.put("status", e.status.name());
            m.put("occurrences", e.occurrences);
            m.put("firstCycle", e.firstCycle);
            m.put("lastCycle", e.lastCycle);
            m.put("subGoalId", e.subGoalId);
            m.put("recurrencesAfterDelivery", e.recurrencesAfterDelivery);
            m.put("deliveredCycle", e.deliveredCycle);
            m.put("endedCycle", e.endedCycle);
            m.put("diagnosisRequested", e.diagnosisRequested);
            if (e.pausedCycle != null) m.put("pausedCycle", e.pausedCycle);
            if (e.prior.seenBefore()) {
                m.put("priorRuns", e.prior.runs());
                m.put("priorEndedRuns", e.prior.endedRuns());
                m.put("priorEndingRung", e.prior.endingRung());
            }
            if (!e.detail.isEmpty()) m.put("detail", e.detail);
            List<Map<String, Object>> qs = new ArrayList<>();
            for (Question q : e.asked) {
                Map<String, Object> qm = new LinkedHashMap<>();
                qm.put("rung", q.rung());
                qm.put("question", q.question());
                qm.put("authority", q.authority());
                qm.put("answer", q.answer());
                qm.put("cycleAsked", q.cycleAsked());
                qm.put("deliveredToSubGoal", q.deliveredToSubGoal());
                qs.add(qm);
            }
            m.put("questions", qs);
            out.add(m);
        }
        return out;
    }
}