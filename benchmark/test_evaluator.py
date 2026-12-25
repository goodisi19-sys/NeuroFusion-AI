import json
import unittest
from pathlib import Path
import evaluator as e

HERE = Path(__file__).resolve().parent

class BenchTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        import hashlib
        corpus=(HERE/"cases.json").read_bytes()
        cls.digest=hashlib.sha256(corpus).hexdigest()
        cls.cases=e.load_cases(corpus.decode("utf-8"))
        cls.fixture=(HERE/"sample.jsonl").read_text(encoding="utf-8")
        cls.rows=e.load_results(cls.fixture,cls.cases)

    def test_corpus_and_fixture(self):
        self.assertEqual(len(self.cases),36)
        self.assertEqual(e.summary(self.cases,self.rows)["correct"],2)

    def test_exact_json_type_and_extra_keys(self):
        case=self.cases["ru08"]
        self.assertEqual(e.grade(case,'{"status":"готово","count":3}'),(True,"correct"))
        self.assertFalse(e.grade(case,'{"status":"готово","count":3,"other":0}')[0])
        self.assertFalse(e.grade(self.cases["logic05"],"0")[0])
        self.assertFalse(e.grade(self.cases["logic09"],"6.0")[0])

    def test_invalid_json_never_evaluated(self):
        for val in ("NaN",'{"a":1,"a":2}',"__import__('os').system('echo hello')",chr(96)*3+"json\nnull\n"+chr(96)*3):
            self.assertEqual(e.grade(self.cases["ru05"],val),(False,"malformed"))

    def test_null_and_alternative(self):
        self.assertTrue(e.grade(self.cases["ru05"],"null")[0])
        self.assertTrue(e.grade(self.cases["ru06"],'"Дверь закрыта"')[0])

    def test_duplicate_rows_rejected(self):
        with self.assertRaises(ValueError):
            e.load_results(self.fixture+self.fixture,self.cases)

    def test_wrong_telemetry_rejected(self):
        row=json.loads(self.fixture.splitlines()[0])
        row["ttft_ms"]=1000
        with self.assertRaises(ValueError):
            e.load_results(json.dumps(row),self.cases)

    def test_synthetic_never_passes(self):
        report=e.compare(self.cases,self.rows,self.rows,self.digest)
        self.assertEqual(report["decision"],"NOT_PROVEN")
        self.assertFalse(report["checks"]["real_measurements"])
        self.assertFalse(report["checks"]["paired_five_repeats"])

    def test_complete_comparison_logic(self):
        # Unit test of thresholds only; these rows are fabricated in memory and NOT evidence.
        base, cand = {}, {}
        tmpl=next(iter(self.rows.values()))
        for key,case in self.cases.items():
            for n in range(1,6):
                entry={**tmpl,"case_id":key,"repeat":n,"answer":json.dumps(case["expected"]),
                       "backend_requested":"cpu","backend_actual":"cpu","synthetic":False}
                base[(key,n)]=entry
                cand[(key,n)]={**entry,"run_id":"candidate","backend_requested":"npu",
                               "backend_actual":"npu","elapsed_ms":200,"decode_ms":100}
        report=e.compare(self.cases,base,cand,self.digest)
        self.assertEqual(report["decision"],"PRELIMINARY_PASS")
        cand[("ru01",1)]["fallback"]=True
        self.assertEqual(e.compare(self.cases,base,cand,self.digest)["decision"],"NOT_PROVEN")

    def test_percentile_nearest_rank(self):
        self.assertEqual(e.percentile([1,2,3,4,5],.95),5)
        self.assertIsNone(e.percentile([], .95))

if __name__=="__main__":
    unittest.main()
