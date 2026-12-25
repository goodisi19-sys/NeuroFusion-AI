"""Tiny synthetic ZIP fixture, never a deployable app or model."""
import importlib.util,pathlib,tempfile,unittest,zipfile
spec=importlib.util.spec_from_file_location("assembler",pathlib.Path(__file__).with_name("assemble-bundled-apk.py"))
a=importlib.util.module_from_spec(spec);spec.loader.exec_module(a)
class AssembleTest(unittest.TestCase):
    def test_roundtrip(self):
        with tempfile.TemporaryDirectory() as d:
            base=pathlib.Path(d)/"base.apk";model=pathlib.Path(d)/"tiny.gguf";out=pathlib.Path(d)/"unsigned.apk"
            with zipfile.ZipFile(base,"w") as z:
                for name in a.REQUIRED:z.writestr(name,b"fixture",compress_type=zipfile.ZIP_DEFLATED)
                z.writestr("META-INF/CERT.SF","old signature")
            model.write_bytes(b"GGUF fixture, not a model")
            a.inject(base,model,out,a.file_sha(base),(a.ASSET,model.stat().st_size,a.file_sha(model)))
            with zipfile.ZipFile(out) as z:
                self.assertEqual(z.read(a.ASSET),model.read_bytes())
                self.assertNotIn("META-INF/CERT.SF",z.namelist())
                self.assertEqual(z.getinfo(a.ASSET).compress_type,zipfile.ZIP_STORED)
                for name in a.REQUIRED:self.assertEqual(z.read(name),b"fixture")
            with self.assertRaises(ValueError):a.inject(base,model,out,a.file_sha(base))
    def test_invalid_model(self):
        with tempfile.TemporaryDirectory() as d:
            base=pathlib.Path(d)/"base.apk";model=pathlib.Path(d)/"tiny.gguf";out=pathlib.Path(d)/"unsigned.apk"
            with zipfile.ZipFile(base,"w") as z:z.writestr("classes.dex","fixture")
            model.write_bytes(b"bad")
            with self.assertRaises(ValueError):a.inject(base,model,out,a.file_sha(base))
            self.assertFalse(out.exists())
if __name__=="__main__":unittest.main()
