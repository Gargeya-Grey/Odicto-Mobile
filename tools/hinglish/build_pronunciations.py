#!/usr/bin/env python3
"""Builds apps/mobile/android/app/src/main/resources/hinglish/pronunciations.tsv.gz.

The app uses that file to recognise an English word that a speech model wrote in Devanagari (see
EnglishPhonetics.kt). It holds the pronunciation of common English words, grouped by their consonants.

Inputs (not stored in this repository):
  1. The CMU Pronouncing Dictionary, file `cmudict.dict` from https://github.com/cmusphinx/cmudict
     (BSD 2-Clause, Copyright Carnegie Mellon University).
  2. SCOWL, folder `final` from the scowl-2020.12.07 archive at http://wordlist.aspell.net/
     (permissive licence, Copyright Kevin Atkinson). SCOWL only chooses which words are common, and which
     spelling is American only ("color" is left out because "colour" has the same pronunciation).
  3. A word count list, file `count_1w.txt` from https://norvig.com/ngrams/ (MIT licence, Peter Norvig).
     It only sets the order of the words that share a consonant key.

Usage:
  python -I tools/hinglish/build_pronunciations.py <cmudict.dict> <scowl/final> <count_1w.txt> <output.tsv.gz>

The output is gzip (a generated table of 27,843 lines is data, not text to review). No timestamp is stored, so the
same inputs give the same bytes. A path that does not end in `.gz` gets the plain text, to read it.

Output line: <consonant key> TAB <word>=<phonemes> [SPACE <word>=<phonemes> ...], commonest word first.
One character per phoneme; the table is PHONES below, and EnglishPhonetics.kt reads the same characters.
"""
import gzip
import io
import re
import sys

# ARPABET to one character. A vowel has two forms where the stress changes how Hindi spells it.
PHONES = {
    'P': 'p', 'B': 'b', 'T': 't', 'D': 'd', 'K': 'k', 'G': 'g', 'CH': 'c', 'JH': 'j', 'F': 'f', 'V': 'v',
    'TH': 'T', 'DH': 'D', 'S': 's', 'Z': 'z', 'SH': 'S', 'ZH': 'Z', 'HH': 'h', 'M': 'm', 'N': 'n', 'NG': 'G',
    'L': 'l', 'R': 'r', 'W': 'w', 'Y': 'y',
    'AA': 'a', 'AE': 'A', 'AH': 'u', 'AH0': 'x', 'AO': 'o', 'AW': 'W', 'AY': 'Y', 'EH': 'e', 'ER': 'R',
    'ER0': 'q', 'EY': 'E', 'IH': 'i', 'IH0': 'I', 'IY': '1', 'OW': 'O', 'OY': 'Q', 'UH': 'U', 'UW': '2',
}
VOWELS = set('aAuxoWYeRqEiI1OQU2')
# The consonant key: sounds that Devanagari spells the same way share a letter; glides are left out.
KEY = {'p': 'p', 'b': 'b', 't': 't', 'd': 'd', 'k': 'k', 'g': 'g', 'c': 'c', 'j': 'j', 'z': 'j', 'Z': 'j',
       'f': 'f', 'T': 'T', 'D': 'D', 's': 's', 'S': 'S', 'h': 'h', 'm': 'n', 'n': 'n', 'l': 'l', 'r': 'r',
       'R': 'r', 'q': 'r'}
TIERS = ['10', '20', '35', '40', '50']
LISTS = ['english-words', 'american-words', 'british-words']
U_LIKE = set('U2x')


def compact(phones):
    out = []
    for phone in phones:
        stress = phone[-1] if phone[-1].isdigit() else ''
        base = phone[:-1] if stress else phone
        out.append(PHONES[base + '0'] if stress == '0' and base + '0' in PHONES else PHONES[base])
    return ''.join(out)


def keys(word, phones):
    """Every consonant key under which a Devanagari spelling of the word can arrive."""
    variants = ['']
    for i, p in enumerate(phones):
        nxt = phones[i + 1] if i + 1 < len(phones) else ''
        if p == 'G':
            options = ['n' if nxt in ('k', 'g') else 'ng']
        elif p == 'j' and nxt in U_LIKE:
            options = ['j', 'd']          # "schedule" is also written with d and y
        elif p == 'z' and i == len(phones) - 1:
            options = ['j', 's']          # a plural s is written as s
        elif p == 'Z':
            options = ['j', 'S']
        elif p in KEY:
            options = [KEY[p]]
        else:
            options = ['']
        variants = [v + o for v in variants for o in options]
    if word.startswith('wh'):
        variants += ['h' + v for v in variants]   # "white" is written with v and h
    return sorted(set(variants))


def open_output(path):
    if not path.endswith('.gz'):
        return io.open(path, 'w', encoding='utf-8', newline='\n')
    packed = gzip.GzipFile(filename='', mode='wb', compresslevel=9, fileobj=io.open(path, 'wb'), mtime=0)
    return io.TextIOWrapper(packed, encoding='utf-8', newline='\n')


def main(cmu_path, scowl_dir, count_path, out_path):
    count_of = {}
    for line in io.open(count_path, encoding='utf-8'):
        parts = line.split()
        if len(parts) == 2 and parts[1].isdigit():
            count_of[parts[0]] = int(parts[1])
    tier_of = {}
    lists_of = {}
    for index, tier in enumerate(TIERS):
        for name in LISTS + ['british_z-words']:
            try:
                handle = io.open('%s/%s.%s' % (scowl_dir, name, tier), encoding='latin-1')
            except IOError:
                continue
            for line in handle:
                word = line.strip()
                if re.match(r'^[a-z]{3,}$', word):
                    lists_of.setdefault(word, set()).add(name)
                    if name in LISTS:
                        tier_of.setdefault(word, index)
    american_only = {w for w, names in lists_of.items() if names == {'american-words'}}
    british = {w for w, names in lists_of.items() if 'british-words' in names}
    groups = {}
    seen = set()
    for line in io.open(cmu_path, encoding='utf-8'):
        line = line.split('#')[0].strip()
        if not line:
            continue
        parts = line.split()
        word = re.sub(r'\(\d+\)$', '', parts[0])
        if word not in tier_of:
            continue
        phones = compact(parts[1:])
        if (word, phones) in seen:
            continue
        seen.add((word, phones))
        for key in keys(word, phones):
            if len(key) >= 2:
                groups.setdefault(key, []).append((-count_of.get(word, 0), tier_of[word], word, phones))
    with open_output(out_path) as out:
        out.write('# Generated by tools/hinglish/build_pronunciations.py from the CMU Pronouncing Dictionary. Do not edit.\n')
        for key in sorted(groups):
            entries = sorted(set(groups[key]))
            british_phones = {phones for _, _, word, phones in entries if word in british}
            entries = [e for e in entries if not (e[2] in american_only and e[3] in british_phones)]
            out.write(key + '\t' + ' '.join('%s=%s' % (word, phones) for _, _, word, phones in entries) + '\n')
    print('words', len({w for w, _ in seen}), 'keys', len(groups))


if __name__ == '__main__':
    main(*sys.argv[1:5])
