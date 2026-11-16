package io.sift.analysis;

/**
 * An implementation of Martin Porter's 1980 English stemming algorithm from scratch.
 * Reference: Porter, 1980, "An algorithm for suffix stripping", Program, 14(3), pp 130-137.
 * Thread-safe: does not mutate shared state.
 */
public final class PorterStemmer {

    public String stem(String word) {
        if (word == null || word.length() <= 2) {
            return word;
        }

        char[] b = word.toCharArray();
        int k = b.length - 1;
        int k0 = 0;

        // Step 1a
        k = step1a(b, k, k0);

        // Step 1b
        k = step1b(b, k, k0);

        // Step 1c
        k = step1c(b, k, k0);

        // Step 2
        k = step2(b, k, k0);

        // Step 3
        k = step3(b, k, k0);

        // Step 4
        k = step4(b, k, k0);

        // Step 5a & 5b
        k = step5(b, k, k0);

        return new String(b, 0, k + 1);
    }

    private static boolean isConsonant(char[] b, int i, int k0) {
        char ch = b[i];
        if (ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u') {
            return false;
        }
        if (ch == 'y') {
            return i == k0 || !isConsonant(b, i - 1, k0);
        }
        return true;
    }

    /**
     * Measure m: number of VC transitions between k0 and k.
     */
    private static int measure(char[] b, int k, int k0) {
        int n = 0;
        int i = k0;
        while (true) {
            if (i > k) return n;
            if (!isConsonant(b, i, k0)) break;
            i++;
        }
        i++;
        while (true) {
            while (true) {
                if (i > k) return n;
                if (isConsonant(b, i, k0)) break;
                i++;
            }
            i++;
            n++;
            while (true) {
                if (i > k) return n;
                if (!isConsonant(b, i, k0)) break;
                i++;
            }
            i++;
        }
    }

    private static boolean vowelInStem(char[] b, int k, int k0) {
        for (int i = k0; i <= k; i++) {
            if (!isConsonant(b, i, k0)) {
                return true;
            }
        }
        return false;
    }

    private static boolean doubleConsonant(char[] b, int i, int k0) {
        if (i < k0 + 1) return false;
        if (b[i] != b[i - 1]) return false;
        return isConsonant(b, i, k0);
    }

    /**
     * *o: ends with consonant, vowel, consonant, where second consonant is not w, x, or y.
     */
    private static boolean cvc(char[] b, int i, int k0) {
        if (i < k0 + 2 || !isConsonant(b, i, k0) || isConsonant(b, i - 1, k0) || !isConsonant(b, i - 2, k0)) {
            return false;
        }
        char ch = b[i];
        return ch != 'w' && ch != 'x' && ch != 'y';
    }

    private static boolean endsWith(char[] b, int k, int k0, String s) {
        int l = s.length();
        int o = k - l + 1;
        if (o < k0) return false;
        for (int i = 0; i < l; i++) {
            if (b[o + i] != s.charAt(i)) return false;
        }
        return true;
    }

    private static int setSuffix(char[] b, int k, String s) {
        int l = s.length();
        // replace suffix from position k - oldLen + 1...
        // Caller computes new end
        for (int i = 0; i < l; i++) {
            b[k + 1 + i] = s.charAt(i);
        }
        return k + l;
    }

    private static int replaceSuffix(char[] b, int k, String oldSuffix, String newSuffix) {
        int stemEnd = k - oldSuffix.length();
        for (int i = 0; i < newSuffix.length(); i++) {
            b[stemEnd + 1 + i] = newSuffix.charAt(i);
        }
        return stemEnd + newSuffix.length();
    }

    private int step1a(char[] b, int k, int k0) {
        if (b[k] == 's') {
            if (endsWith(b, k, k0, "sses")) {
                k -= 2;
            } else if (endsWith(b, k, k0, "ies")) {
                k -= 2; // ies -> i (len 3 -> len 1, decrease k by 2)
            } else if (b[k - 1] != 's') {
                k--;
            }
        }
        return k;
    }

    private int step1b(char[] b, int k, int k0) {
        if (endsWith(b, k, k0, "eed")) {
            if (measure(b, k - 3, k0) > 0) {
                k--;
            }
        } else if ((endsWith(b, k, k0, "ed") && vowelInStem(b, k - 2, k0))
                || (endsWith(b, k, k0, "ing") && vowelInStem(b, k - 3, k0))) {
            k = endsWith(b, k, k0, "ed") ? k - 2 : k - 3;
            if (endsWith(b, k, k0, "at")) {
                b[k + 1] = 'e';
                k++;
            } else if (endsWith(b, k, k0, "bl")) {
                b[k + 1] = 'e';
                k++;
            } else if (endsWith(b, k, k0, "iz")) {
                b[k + 1] = 'e';
                k++;
            } else if (doubleConsonant(b, k, k0)) {
                char ch = b[k];
                if (ch != 'l' && ch != 's' && ch != 'z') {
                    k--;
                }
            } else if (measure(b, k, k0) == 1 && cvc(b, k, k0)) {
                b[k + 1] = 'e';
                k++;
            }
        }
        return k;
    }

    private int step1c(char[] b, int k, int k0) {
        if (endsWith(b, k, k0, "y") && vowelInStem(b, k - 1, k0)) {
            b[k] = 'i';
        }
        return k;
    }

    private int step2(char[] b, int k, int k0) {
        if (k <= k0) return k;
        switch (b[k - 1]) {
            case 'a' -> {
                if (endsWith(b, k, k0, "ational")) {
                    if (measure(b, k - 7, k0) > 0) return replaceSuffix(b, k, "ational", "ate");
                } else if (endsWith(b, k, k0, "tional")) {
                    if (measure(b, k - 6, k0) > 0) return replaceSuffix(b, k, "tional", "tion");
                }
            }
            case 'c' -> {
                if (endsWith(b, k, k0, "enci")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "enci", "ence");
                } else if (endsWith(b, k, k0, "anci")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "anci", "ance");
                }
            }
            case 'e' -> {
                if (endsWith(b, k, k0, "izer")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "izer", "ize");
                }
            }
            case 'l' -> {
                if (endsWith(b, k, k0, "bli")) {
                    if (measure(b, k - 3, k0) > 0) return replaceSuffix(b, k, "bli", "ble");
                } else if (endsWith(b, k, k0, "alli")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "alli", "al");
                } else if (endsWith(b, k, k0, "entli")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "entli", "ent");
                } else if (endsWith(b, k, k0, "eli")) {
                    if (measure(b, k - 3, k0) > 0) return replaceSuffix(b, k, "eli", "e");
                } else if (endsWith(b, k, k0, "ousli")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "ousli", "ous");
                }
            }
            case 'o' -> {
                if (endsWith(b, k, k0, "ization")) {
                    if (measure(b, k - 7, k0) > 0) return replaceSuffix(b, k, "ization", "ize");
                } else if (endsWith(b, k, k0, "ation")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "ation", "ate");
                } else if (endsWith(b, k, k0, "ator")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "ator", "ate");
                }
            }
            case 's' -> {
                if (endsWith(b, k, k0, "alism")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "alism", "al");
                } else if (endsWith(b, k, k0, "iveness")) {
                    if (measure(b, k - 7, k0) > 0) return replaceSuffix(b, k, "iveness", "ive");
                } else if (endsWith(b, k, k0, "fulness")) {
                    if (measure(b, k - 7, k0) > 0) return replaceSuffix(b, k, "fulness", "ful");
                } else if (endsWith(b, k, k0, "ousness")) {
                    if (measure(b, k - 7, k0) > 0) return replaceSuffix(b, k, "ousness", "ous");
                }
            }
            case 't' -> {
                if (endsWith(b, k, k0, "aliti")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "aliti", "al");
                } else if (endsWith(b, k, k0, "iviti")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "iviti", "ive");
                } else if (endsWith(b, k, k0, "biliti")) {
                    if (measure(b, k - 6, k0) > 0) return replaceSuffix(b, k, "biliti", "ble");
                }
            }
        }
        return k;
    }

    private int step3(char[] b, int k, int k0) {
        if (k <= k0) return k;
        switch (b[k]) {
            case 'e' -> {
                if (endsWith(b, k, k0, "icate")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "icate", "ic");
                } else if (endsWith(b, k, k0, "ative")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "ative", "");
                } else if (endsWith(b, k, k0, "alize")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "alize", "al");
                }
            }
            case 'i' -> {
                if (endsWith(b, k, k0, "iciti")) {
                    if (measure(b, k - 5, k0) > 0) return replaceSuffix(b, k, "iciti", "ic");
                }
            }
            case 'l' -> {
                if (endsWith(b, k, k0, "ical")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "ical", "ic");
                } else if (endsWith(b, k, k0, "ful")) {
                    if (measure(b, k - 3, k0) > 0) return replaceSuffix(b, k, "ful", "");
                }
            }
            case 's' -> {
                if (endsWith(b, k, k0, "ness")) {
                    if (measure(b, k - 4, k0) > 0) return replaceSuffix(b, k, "ness", "");
                }
            }
        }
        return k;
    }

    private int step4(char[] b, int k, int k0) {
        if (k <= k0 + 1) return k;
        switch (b[k - 1]) {
            case 'a' -> {
                if (endsWith(b, k, k0, "al") && measure(b, k - 2, k0) > 1) return k - 2;
            }
            case 'c' -> {
                if (endsWith(b, k, k0, "ance") && measure(b, k - 4, k0) > 1) return k - 4;
                if (endsWith(b, k, k0, "ence") && measure(b, k - 4, k0) > 1) return k - 4;
                if (endsWith(b, k, k0, "ic") && measure(b, k - 2, k0) > 1) return k - 2;
            }
            case 'e' -> {
                if (endsWith(b, k, k0, "er") && measure(b, k - 2, k0) > 1) return k - 2;
            }
            case 'i' -> {
                if (endsWith(b, k, k0, "ic") && measure(b, k - 2, k0) > 1) return k - 2;
            }
            case 'l' -> {
                if (endsWith(b, k, k0, "able") && measure(b, k - 4, k0) > 1) return k - 4;
                if (endsWith(b, k, k0, "ible") && measure(b, k - 4, k0) > 1) return k - 4;
            }
            case 'n' -> {
                if (endsWith(b, k, k0, "ant") && measure(b, k - 3, k0) > 1) return k - 3;
                if (endsWith(b, k, k0, "ement") && measure(b, k - 5, k0) > 1) return k - 5;
                if (endsWith(b, k, k0, "ment") && measure(b, k - 4, k0) > 1) return k - 4;
                if (endsWith(b, k, k0, "ent") && measure(b, k - 3, k0) > 1) return k - 3;
            }
            case 'o' -> {
                if (endsWith(b, k, k0, "ion")) {
                    int stemEnd = k - 3;
                    if (stemEnd >= k0 && (b[stemEnd] == 's' || b[stemEnd] == 't') && measure(b, stemEnd, k0) > 1) {
                        return stemEnd;
                    }
                }
                if (endsWith(b, k, k0, "ou") && measure(b, k - 2, k0) > 1) return k - 2;
            }
            case 's' -> {
                if (endsWith(b, k, k0, "ism") && measure(b, k - 3, k0) > 1) return k - 3;
            }
            case 't' -> {
                if (endsWith(b, k, k0, "ate") && measure(b, k - 3, k0) > 1) return k - 3;
                if (endsWith(b, k, k0, "iti") && measure(b, k - 3, k0) > 1) return k - 3;
            }
            case 'u' -> {
                if (endsWith(b, k, k0, "ous") && measure(b, k - 3, k0) > 1) return k - 3;
            }
            case 'v' -> {
                if (endsWith(b, k, k0, "ive") && measure(b, k - 3, k0) > 1) return k - 3;
            }
            case 'z' -> {
                if (endsWith(b, k, k0, "ize") && measure(b, k - 3, k0) > 1) return k - 3;
            }
        }
        return k;
    }

    private int step5(char[] b, int k, int k0) {
        // Step 5a
        if (b[k] == 'e') {
            int a = measure(b, k - 1, k0);
            if (a > 1 || (a == 1 && !cvc(b, k - 1, k0))) {
                k--;
            }
        }
        // Step 5b
        if (b[k] == 'l' && doubleConsonant(b, k, k0) && measure(b, k - 1, k0) > 1) {
            k--;
        }
        return k;
    }
}
