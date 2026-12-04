"""Generate FSRS-5 reference vectors from py-fsrs==5.1.3 (fuzz off) as Kotlin source."""
import random, sys
from datetime import datetime, timezone, timedelta
import fsrs
from fsrs import Scheduler, Card, Rating, State

assert len(fsrs.fsrs.DEFAULT_PARAMETERS) == 19
EPOCH = datetime(1970, 1, 1, tzinfo=timezone.utc)
START = datetime(2026, 1, 5, 8, 30, tzinfo=timezone.utc)
MS = timedelta(milliseconds=1)
STATE = {State.Learning: "LEARNING", State.Review: "REVIEW", State.Relearning: "RELEARNING"}
H = timedelta(hours=1); M = timedelta(minutes=1); D = timedelta(days=1)

def ms(dt): return (dt - EPOCH) // MS

def run(name, retention, max_ivl, plan):
    """plan: list of (rating, when) where when(card, last_time) -> review datetime."""
    sch = Scheduler(desired_retention=retention, maximum_interval=max_ivl, enable_fuzzing=False)
    card = Card(card_id=1, due=START)
    t = START
    steps = []
    for rating, when in plan:
        t = when(card, t)
        card, _ = sch.review_card(card, Rating(rating), t)
        steps.append((rating, ms(t), STATE[card.state], card.stability, card.difficulty, ms(card.due), card.step or 0))
    return (name, retention, max_ivl, steps)

at_due = lambda c, t: c.due
def after_due(delta): return lambda c, t: c.due + delta
def after_last(delta): return lambda c, t: t + delta

scenarios = []
R = after_due(timedelta(0))
# hand-crafted step / transition cases
scenarios.append(run("goodPath", 0.9, 36500, [(3, at_due)] + [(3, R)] * 7))
scenarios.append(run("firstEasy", 0.9, 36500, [(4, at_due), (4, R), (4, R), (4, R), (4, R)]))
scenarios.append(run("learningHardThenGood", 0.9, 36500, [(2, at_due), (2, R), (3, R), (2, R), (3, R), (3, R)]))
scenarios.append(run("learningAgainLoop", 0.9, 36500, [(1, at_due), (1, R), (3, R), (1, R), (3, R), (3, R), (3, R)]))
scenarios.append(run("learningAgainAfterDays", 0.9, 36500, [(3, at_due), (1, after_last(3 * D)), (3, after_last(2 * D)), (3, R), (3, R)]))
scenarios.append(run("lapseAndRelearn", 0.9, 36500, [(3, at_due), (3, R), (3, R), (3, R), (1, R), (2, R), (1, R), (3, R), (3, R), (3, R)]))
scenarios.append(run("relearningEasy", 0.9, 36500, [(4, at_due), (4, R), (1, R), (4, R), (3, R)]))
scenarios.append(run("relearningLate", 0.9, 36500, [(4, at_due), (3, R), (1, R), (3, after_last(5 * D)), (3, R)]))
scenarios.append(run("difficultyToTen", 0.9, 36500, [(1, at_due)] + [(1, after_last(23 * H))] * 3 + [(1, R)] * 8 + [(3, R)] * 3))
scenarios.append(run("difficultyToOne", 0.9, 36500, [(4, at_due)] + [(4, R)] * 10))
for gap_name, gap in (("23h59m", 23 * H + 59 * M), ("24h", 24 * H)):
    scenarios.append(run("learningGap" + gap_name, 0.9, 36500, [(3, at_due), (3, after_last(gap)), (3, R)]))
    scenarios.append(run("reviewGap" + gap_name, 0.9, 36500, [(4, at_due), (3, after_last(gap)), (2, after_last(gap)), (3, R)]))
    scenarios.append(run("relearningGap" + gap_name, 0.9, 36500, [(4, at_due), (3, R), (1, R), (2, after_last(gap)), (3, after_last(gap)), (3, R)]))
scenarios.append(run("sameDayReviewAgain", 0.9, 36500, [(4, at_due), (1, after_last(2 * H)), (3, R), (3, R)]))
scenarios.append(run("lateReviews", 0.9, 36500, [(3, at_due), (3, R), (3, after_due(30 * D)), (2, after_due(100 * D)), (4, after_due(400 * D)), (1, after_due(50 * D)), (3, R)]))
scenarios.append(run("earlyReviews", 0.9, 36500, [(4, at_due), (3, R), (3, after_last(2 * D)), (3, after_last(3 * D)), (2, after_last(1 * D)), (3, R)]))
scenarios.append(run("retention080", 0.8, 36500, [(3, at_due)] + [(3, R)] * 5 + [(1, R), (3, R), (4, R), (2, R)]))
scenarios.append(run("retention095", 0.95, 36500, [(3, at_due)] + [(3, R)] * 5 + [(1, R), (3, R), (4, R), (2, R)]))
scenarios.append(run("retention070Easy", 0.7, 36500, [(4, at_due)] + [(4, R)] * 6))
scenarios.append(run("maxInterval30", 0.9, 30, [(4, at_due)] + [(4, R)] * 5 + [(3, R)] * 3))
scenarios.append(run("tinyStabilityFloor", 0.97, 36500, [(1, at_due), (2, R), (3, R), (3, R)]))  # S < 0.5 -> 1 day floor

# random sequences
rng = random.Random(20261204)
OFFSETS = [timedelta(0), timedelta(0), 2 * H, 5 * H, 3 * D, 17 * D]
for i in range(16):
    retention = rng.choice([0.9, 0.9, 0.85, 0.93])
    plan = [(rng.choice([1, 2, 3, 3, 4]), at_due)]
    for _ in range(rng.randint(8, 14)):
        rating = rng.choices([1, 2, 3, 4], weights=[2, 2, 6, 1])[0]
        kind = rng.random()
        if kind < 0.15:
            when = after_last(rng.choice([30 * M, 6 * H, 23 * H + 59 * M, 24 * H, 2 * D]))
        else:
            when = after_due(rng.choice(OFFSETS))
        plan.append((rating, when))
    scenarios.append(run(f"random{i:02d}", retention, 36500, plan))

# retrievability: whole-day offsets after a review
retr = []
for name, ret, mx, steps in scenarios[:8]:
    last = steps[-1]
    sch_card_s = last[3]
    for k in (0, 1, 3, 10, 50, 365):
        c = Card(card_id=1, state=State.Review, stability=sch_card_s, difficulty=last[4],
                 due=START, last_review=EPOCH + last[1] * MS)
        retr.append((sch_card_s, last[1], last[1] + k * 86400000, c.get_retrievability(EPOCH + (last[1] + k * 86400000) * MS)))

out = []
w = out.append
w("// GENERATED by gen_vectors.py from py-fsrs==5.1.3 (FSRS-5, 19 weights, DEFAULT_PARAMETERS),")
w("// enable_fuzzing=False, learning_steps=(1m, 10m), relearning_steps=(10m,). Do not edit by hand.")
w("package dev.flecart.reading.srs")
w("")
w("import dev.flecart.reading.model.CardState")
w("")
w("internal object ReferenceVectors {")
w("    data class Step(val rating: Int, val nowMillis: Long, val state: CardState, val stability: Double, val difficulty: Double, val dueMillis: Long, val step: Int)")
w("    data class Scenario(val name: String, val desiredRetention: Double, val maximumIntervalDays: Int, val steps: List<Step>)")
w("    data class Retr(val stability: Double, val lastReviewMillis: Long, val nowMillis: Long, val expected: Double)")
w("")
w("    val scenarios: List<Scenario> = listOf(")
for name, ret, mx, steps in scenarios:
    w(f"        Scenario({name!r}.replace('\\'', '\"'), {ret!r}, {mx}, listOf(".replace("'", '"') if False else f'        Scenario("{name}", {ret!r}, {mx}, listOf(')
    for (rt, now, st, s, d, due, step) in steps:
        w(f"            Step({rt}, {now}L, CardState.{st}, {float(s)!r}, {float(d)!r}, {due}L, {step}),")
    w("        )),")
w("    )")
w("")
w("    val retrievability: List<Retr> = listOf(")
for s, lr, now, e in retr:
    w(f"        Retr({float(s)!r}, {lr}L, {now}L, {float(e)!r}),")
w("    )")
w("}")
print("\n".join(out))
print(f"scenarios={len(scenarios)} steps={sum(len(s[3]) for s in scenarios)}", file=sys.stderr)
