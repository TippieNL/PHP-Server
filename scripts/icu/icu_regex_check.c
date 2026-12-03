// Part of scripts/check_regex_icu.sh: compiles each regex with ICU (Android's regex engine).
// Compiles each regex (one per line in argv[1]) with ICU — the engine behind
// Android's java.util.regex — and runs it over every line of argv[2].
#include <stdio.h>
#include <string.h>
#include <unicode/uregex.h>
#include <unicode/utext.h>
int main(int argc, char **argv) {
  FILE *pf = fopen(argv[1], "r"); char pat[2048]; int bad = 0;
  while (fgets(pat, sizeof pat, pf)) {
    pat[strcspn(pat, "\n")] = 0; if (!*pat) continue;
    UErrorCode st = U_ZERO_ERROR; UParseError pe;
    UText *pt = utext_openUTF8(NULL, pat, -1, &st);
    URegularExpression *re = uregex_openUText(pt, 0, &pe, &st);
    if (U_FAILURE(st)) { printf("COMPILE FAIL %-28s offset %d : %s\n", u_errorName(st), pe.offset, pat); bad++; continue; }
    FILE *tf = fopen(argv[2], "r"); char line[4096]; int matches = 0, ok = 1;
    while (fgets(line, sizeof line, tf)) {
      line[strcspn(line, "\n")] = 0;
      UErrorCode s2 = U_ZERO_ERROR; UText *ut = utext_openUTF8(NULL, line, -1, &s2);
      uregex_setUText(re, ut, &s2);
      while (uregex_findNext(re, &s2)) matches++;
      if (U_FAILURE(s2)) { printf("MATCH FAIL %s on [%s]: %s\n", u_errorName(s2), line, pat); ok = 0; bad++; }
      utext_close(ut);
    }
    fclose(tf);
    if (ok) printf("ok  %4d matches  %s\n", matches, pat);
    uregex_close(re);
  }
  return bad != 0;
}
