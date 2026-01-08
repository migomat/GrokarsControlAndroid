sh
# 1. Sprawdź czy jesteś na branchu v2
git branch

# 2. Dodaj zmiany i zrób commit dla v2
git add .
git commit -m "Wersja v2 - z obsługą wizji (CameraX)"

# Teraz masz obie wersje bezpiecznie zapisane:
# 'git checkout v1' - przełączy Cię do wersji bez kamery
# 'git checkout v2' - przełączy Cię do wersji z kamerą