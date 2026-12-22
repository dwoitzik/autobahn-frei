"""Record the fixed sentences of the app with Qwen3-TTS and check every clip by speech recognition.

usage: voices.py REFERENCE.wav OUTDIR      needs: pip install qwen-tts faster-whisper soundfile (and torch)

The reference voices are synthetic: they were described in words to the VoiceDesign model, no person was copied.
Existing clips are kept, so an aborted run continues.
"""
import os, re, sys, numpy as np, soundfile as sf, torch
from faster_whisper import WhisperModel
from qwen_tts import Qwen3TTSModel

REF_TEXT = "Frei für vierzehn Kilometer. Gleich hundertzwanzig."
ONES = "null ein zwei drei vier fünf sechs sieben acht neun zehn elf zwölf dreizehn vierzehn fünfzehn sechzehn siebzehn achtzehn neunzehn".split()
TENS = "x x zwanzig dreißig vierzig fünfzig sechzig siebzig achtzig neunzig".split()


def word(n):
    if n >= 100:
        return "hundert" + (word(n - 100) if n > 100 else "")
    if n < 20:
        return ONES[n]
    return (ONES[n % 10] + "und" if n % 10 else "") + TENS[n // 10]


def sentences():
    for km in [*range(3, 31), *range(35, 101, 5), *range(110, 201, 10)]:
        yield "free_%d" % km, "Frei für %s Kilometer." % word(km), str(km)
    for key, start in ("soon", "Gleich"), ("now", "Achtung, jetzt"):
        for v in range(30, 131, 10):
            yield "%s_%d" % (key, v), "%s %s." % (start, word(v)), str(v)
        yield key + "_dynamic", start + " dynamisches Tempolimit.", "dynamisch"
        yield key + "_end", start + " nicht mehr frei.", "nicht mehr frei"
        yield key + "_limit", start + " Tempolimit.", "tempolimit"


def heard(asr, wav, rate):
    n = int(len(wav) * 16000 / rate)
    x = np.interp(np.linspace(0, len(wav) - 1, n), np.arange(len(wav)), wav).astype("float32")
    text = " ".join(s.text for s in asr.transcribe(x, language="de", beam_size=5)[0]).lower()
    for n in range(200, 2, -1):  # numbers may come back as words
        text = re.sub(r"\b%s\b" % word(n), str(n), text)
    return text


def correct(key, want, text):
    start = {"free": "frei", "soon": "gleich", "now": "jetzt"}[key.split("_")[0]]
    if start not in text:
        return False
    if want.isdigit():
        return re.findall(r"\d+", text) == [want]
    return want in text and not re.search(r"\d", text)


def trim(wav, rate):
    """Cut silence, keep 40 ms, bring to equal loudness."""
    level = np.abs(wav) > 0.01 * np.abs(wav).max()
    a, b = np.argmax(level), len(wav) - np.argmax(level[::-1])
    wav = wav[max(0, a - rate // 25):b + rate // 25]
    loud = wav[np.abs(wav) > 0.05 * np.abs(wav).max()]
    return np.clip(wav * (0.16 / np.sqrt(np.mean(loud ** 2))), -0.97, 0.97)


def main():
    ref, out = sys.argv[1:]
    os.makedirs(out, exist_ok=True)
    torch.set_num_threads(int(os.environ.get("THREADS", "10")))
    model = Qwen3TTSModel.from_pretrained("Qwen/Qwen3-TTS-12Hz-0.6B-Base", device_map="cpu", dtype=torch.float32)
    prompt = model.create_voice_clone_prompt(ref_audio=ref, ref_text=REF_TEXT)
    asr = WhisperModel("small", device="cpu", compute_type="int8")
    for attempt in range(8):
        todo = [s for s in sentences() if not os.path.exists("%s/%s.ogg" % (out, s[0]))]
        print("attempt", attempt, "missing", len(todo), flush=True)
        if not todo:
            return
        torch.manual_seed(100 + attempt)
        for i in range(0, len(todo), 8):
            part = todo[i:i + 8]
            wavs, rate = model.generate_voice_clone(text=[t for _, t, _ in part], language=["German"] * len(part),
                                                    voice_clone_prompt=prompt, max_new_tokens=70)
            for (key, _, want), wav in zip(part, wavs):
                wav = trim(np.asarray(wav, "float32"), rate)
                text = heard(asr, wav, rate)
                ok = correct(key, want, text) and 0.6 < len(wav) / rate < 4.5
                print(key, "%.2fs" % (len(wav) / rate), "ok" if ok else "REJECTED", text.strip(), flush=True)
                if ok:
                    sf.write("%s/%s.ogg" % (out, key), wav, rate, format="OGG", subtype="VORBIS")
    raise SystemExit("some sentences could not be recorded")


if __name__ == "__main__":
    main()
