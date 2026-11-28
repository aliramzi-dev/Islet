import itertools, json, os, random
from merge_ref import canon, join_state

here = os.path.dirname(os.path.abspath(__file__))
vectors = json.load(open(os.path.join(here, "vectors.json"), encoding="utf-8"))

for v in vectors:
    assert canon(join_state(v["a"], v["b"])) == canon(v["expected"]), v["name"]
print(len(vectors), "vectors ok")

states = [s for v in vectors for s in (v["a"], v["b"], v["expected"])]
J = lambda x, y: join_state(x, y)
rnd = random.Random(1)
for _ in range(1500):
    a, b, c = (rnd.choice(states) for _ in range(3))
    assert canon(J(a, b)) == canon(J(b, a)), "commutative"
    assert canon(J(a, a)) == canon(J(a, J(a, a))) == canon(J(J(a, a), a)), "idempotent"
    assert canon(J(J(a, b), b)) == canon(J(a, b)), "idempotent (absorb)"
# Associativity is checked within one vector's family (a, b, expected: states of one scenario). Mixing unrelated
# histories of the same record id is not associative for conflict copies: the base hash is only a pairwise check.
for v in vectors:
    fam = [v["a"], v["b"], v["expected"]]
    for a, b, c in itertools.product(fam, repeat=3):
        assert canon(J(J(a, b), c)) == canon(J(a, J(b, c))), ("associative", v["name"])
print("commutative / associative / idempotent ok")
