#!/usr/bin/env python3
"""Synthesizes the app's small UI feedback tones into app/src/main/res/raw/.

The set is a quiet grammar, not decoration: one soft note when a message leaves and when a turn
starts, a faint wooden tick for a step in the event stream, an even two-knock chime when DSH needs
an answer, a consonant fifth when a result lands, and three falling notes when something failed.
A button press is felt through the haptic channel only, so it has no tone here. Every tone is a
struck note (inharmonic partials whose highs die first), sits behind a 4 ms attack, and is mastered
to a peak of -16…-25 dBFS so it stays pleasant at the media volume the user already chose.

Run: python3 tools/make_feedback_sounds.py
"""
import math
import struct
import wave
from pathlib import Path

RATE = 22050
OUT = Path(__file__).resolve().parent.parent / "app/src/main/res/raw"

NOTE = {
    "A4": 440.0, "D4": 293.66, "E4": 329.63, "F4": 349.23, "G4": 392.0,
    "A5": 880.0, "E5": 659.26, "D5": 587.33, "G5": 783.99, "B5": 987.77, "D6": 1174.66,
}


def attack(t, seconds=0.004):
    """A short raised-cosine attack so a struck tone never starts with a click."""
    x = t / max(seconds, 1e-6)
    return 0.5 - 0.5 * math.cos(min(x, 1.0) * math.pi)


def end(t, length, seconds=0.010):
    left = length - t
    return 1.0 if left >= seconds else max(0.0, left / max(seconds, 1e-6))


def struck(freq, length, partials, decay, strike=0.004, glide=None):
    """A struck note: each partial is (ratio, level, decay factor); higher partials die sooner."""
    n = int(RATE * length)
    out = [0.0] * n
    for i in range(n):
        t = i / RATE
        phase = 0.0
        if glide is not None:
            to, over = glide
            ease = 1.0 - math.exp(-t / over)
            phase = 2.0 * math.pi * (freq + (to - freq) * ease) * t
        else:
            phase = 2.0 * math.pi * freq * t
        v = 0.0
        for ratio, level, speed in partials:
            v += level * math.sin(ratio * phase) * math.exp(-t / (decay * speed))
        out[i] = v * attack(t, strike) * end(t, length)
    return out


def bell(freq, length=0.6, decay=0.22, **kw):
    """A soft glass note: hum below, bright inharmonic partials that vanish first."""
    return struck(freq, length, [(0.5, 0.05, 1.3), (1.0, 1.0, 1.0), (2.0, 0.26, 0.55),
                                 (2.9, 0.12, 0.30), (5.1, 0.05, 0.14)], decay, **kw)


def wood(freq, length=0.12, decay=0.035, **kw):
    """A short wooden tick: a couple of fast, bright partials."""
    return struck(freq, length, [(1.0, 1.0, 1.0), (3.9, 0.30, 0.20), (8.8, 0.06, 0.10)], decay, **kw)


def felt(freq, length=0.6, decay=0.16, **kw):
    """Something went wrong: round and dull, no bright partials to sting."""
    return struck(freq, length, [(1.0, 1.0, 1.0), (2.0, 0.12, 0.5), (3.0, 0.04, 0.3)], decay, **kw)


def quiet_room(mono, length, wet=0.16):
    """A tiny decaying room: filtered noise added after the note, never a reverb plugin."""
    n = len(mono)
    tail = int(RATE * length * 0.45)
    out = list(mono) + [0.0] * max(0, n + tail - len(mono))
    seed = 0x9E3779B1
    prev = 0.0
    for i in range(len(out)):
        if i >= len(mono) - 1:
            k = i - (len(mono) - 1)
            if k >= tail:
                break
            seed = (seed * 1664525 + 1013904223) & 0xFFFFFFFF
            white = ((seed >> 9) / float(1 << 23)) - 1.0
            # Darkening one-pole: the highs leave first, which reads as a small soft space.
            prev = prev * 0.82 + white * 0.18
            out[i] += prev * math.exp(-k / (RATE * 0.06)) * wet
    return out


def place(mix, note, at, level=1.0):
    start = int(RATE * at)
    need = start + len(note)
    if need > len(mix):
        mix.extend([0.0] * (need - len(mix)))
    for i, v in enumerate(note):
        mix[start + i] += v * level


def master(mix, peak_db):
    top = max(1e-9, max(abs(v) for v in mix))
    gain = (10.0 ** (peak_db / 20.0)) / top
    n = len(mix)
    out = []
    for i, v in enumerate(mix):
        left = (n - i) / RATE
        fade = 1.0 if left >= 0.012 else max(0.0, left / 0.012)
        out.append(max(-1.0, min(1.0, v * gain * fade)))
    return out


def write(name, samples):
    path = OUT / f"{name}.wav"
    frames = b"".join(struct.pack("<h", int(round(v * 32767))) for v in samples)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(frames)
    print(f"{path.name}: {len(samples) / RATE:.2f}s, {path.stat().st_size} bytes")


def main():
    OUT.mkdir(parents=True, exist_ok=True)

    # A message lifts off: one glass note rising a fourth (A4 → D5), soft at the top.
    write("sfx_send", master(quiet_room(bell(NOTE["A4"], 0.42, 0.085, glide=(NOTE["D5"], 0.045)), 0.5), -18))

    # A turn starts running: one low, round note that settles rather than announces.
    write("sfx_start", master(quiet_room(bell(NOTE["G4"], 0.40, 0.11), 0.45), -21))

    # A step in the event stream (a tool call): barely there, gated elsewhere.
    write("sfx_step", master(wood(1180, 0.06, 0.014), -25))

    # A result landed: a consonant fifth, E5 then B5 (120 ms apart), letting the second ring.
    mix = [0.0] * 1
    place(mix, bell(NOTE["E5"], 0.85, 0.25), 0.0, 0.8)
    place(mix, bell(NOTE["B5"], 0.95, 0.33), 0.12, 0.85)
    write("sfx_done", master(quiet_room(mix, 1.1, 0.20), -16))

    # Something failed: three falling round notes (A4 F4 D4), the last one held.
    mix = [0.0] * 1
    for at, name, level, decay in ((0.0, "A4", 1.0, 0.10), (0.09, "F4", 0.86, 0.10), (0.18, "D4", 0.82, 0.24)):
        place(mix, felt(NOTE[name], 0.7, decay), at, level)
    write("sfx_error", master(quiet_room(mix, 0.9, 0.15), -16))

    # DSH needs an answer (approval or question): two even knocks, like a knuckle on glass.
    mix = [0.0] * 1
    for at in (0.0, 0.16):
        place(mix, wood(NOTE["D5"], 0.10, 0.030), at, 0.5)
        place(mix, bell(NOTE["D6"], 0.38, 0.075), at, 0.7)
    write("sfx_ask", master(quiet_room(mix, 0.8, 0.18), -16))


if __name__ == "__main__":
    main()
