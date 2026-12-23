"""Offline English alignment experiment. No changes to the Android app or database."""
from difflib import SequenceMatcher
import re
from typing import NamedTuple


class Word(NamedTuple):
    start: int
    text: str


def key(text):
    return re.sub("[^a-z0-9]", "", text.lower())


def align(fast, quality, duration, *, selective=False):
    """Assign Fast timestamps to exact matches, or request a timed retry (ms).

    Both inputs must already be tokenized. Preserve the one-shot words and
    punctuation. A retry covers unmatched words from either engine, including
    words potentially dropped by one-shot. Surrounding context is added by the
    caller. A missing anchor at either end extends to the edge of the clip.
    """
    if any(not 0 <= w.start < duration for w in fast):
        raise ValueError("Timestamp outside clip")
    if any(a.start >= b.start for a, b in zip(fast, fast[1:])):
        raise ValueError("Fast timestamps must increase")
    matches = SequenceMatcher(None, [key(w.text) for w in fast],
                              [key(w) for w in quality], autojunk=False)
    mapped = [None] * len(quality)
    retries = []
    for tag, i, j, a, b in matches.get_opcodes():
        if tag == "equal":
            for index in range(a, b):
                mapped[index] = fast[i + index - a].start
            continue
        if selective and i > 0 and j < len(fast) and a > 0 and b < len(quality):
            # A bounded substitution changes spelling without changing word count.
            # Preserve the one-shot wording even if Fast omitted an article.
            if b == a and j == i + 1:
                continue
            if j - i == b - a == 1:
                mapped[a] = fast[i].start
                continue
            # Repartition a short compound by character overlap (roadmap -> road map).
            if (0 < j - i <= 2 and 0 < b - a <= 2 and
                    ''.join(key(w.text) for w in fast[i:j]) == ''.join(key(t) for t in quality[a:b])):
                span = fast[j].start - fast[i].start
                if b - a <= span <= 1200:
                    sizes = [len(key(t)) for t in quality[a:b]]
                    mapped[a] = fast[i].start
                    if len(sizes) == 2:
                        mapped[a+1] = fast[i].start + max(1, min(span-1, round(span*sizes[0]/sum(sizes))))
                    continue
        # Start at the preceding anchor to catch omitted words. Do not
        # interpolate across arbitrary insertions or replace neighboring speech.
        start = fast[i - 1].start if i else 0
        end = fast[j].start if j < len(fast) else duration
        if end <= start:
            end = min(duration, start + 500)
        if retries and start - retries[-1][1] <= 2000:
            start = retries.pop()[0]
        retries.append((start, end))
    return mapped, retries


def unique_triplets(words):
    """Use only unambiguous, three-word matches for timing comparisons."""
    seen = {}
    for left, middle, right in zip(words, words[1:], words[2:]):
        phrase = tuple(key(w.text) for w in (left, middle, right))
        seen[phrase] = middle.start if phrase not in seen else None
    return {k: v for k, v in seen.items() if v is not None}


def combine(quality, mapped, ranges, retries):
    """Replace uncertain intervals with timed retry words for comparison.

    The output is experimental. Callers must inspect empty retry intervals and
    boundary changes before considering them for a production transcript.
    """
    def inside(t):
        return any(start <= t < end for start, end in ranges)
    words = [Word(t, text) for text, t in zip(quality, mapped)
             if t is not None and not inside(t)]
    words.extend(w for w in retries if inside(w.start))
    return sorted(words)
