# Aurora

Wekker-app voor je S24, in de geest van Sleep as Android. Geen account, geen reclame, geen trackers.

- **Wekkers** met herhaling per dag, eigen geluid, volume dat langzaam opbouwt, trillen en snooze (met maximum).
- **Zonsopgang**: X minuten voor de wekker kleurt je scherm van nacht naar daglicht en wordt het steeds feller. De **zaklamp** kan mee opkomen, van zwak naar fel.
- **Slimme lampen** via je eigen Home Assistant: X minuten vooraf gaan gekozen lampen zacht aan tot het percentage dat je kiest.
- **Ben je echt wakker?** X minuten na het uitzetten vraagt Aurora of je wakker bent. Loop je rond of gebruik je je telefoon, dan vervalt die vraag vanzelf. Antwoord je niet op tijd, dan gaat je wekker opnieuw af.
- **Slaapteller** die elke avond vanzelf begint: van je laatste aanraking tot je wekker. Ligt de telefoon op je matras, dan is het een echte meting, anders staat er "geschat".
- **Slaap meten** met de bewegingssensor: telefoon op je matras, één meetwaarde per seconde. Toont slaap, onrust en wakker liggen. Geen verzonnen diepe slaap of REM.
- **Timers**: meerdere tegelijk, pauze, +1 min, met aftelling in je meldingen.
- **Wereldklok** met steden, tijdsverschil en dag/nacht.
- Uitzetten door **ingedrukt te houden**, zodat je hem niet half slapend uitzet. Na 10 min zonder reactie snoozet hij vanzelf.

## Installatie

Obtainium → `https://github.com/lawson-noa/aurora`. Open daarna Aurora → Instellingen → **Betrouwbaarheid** en zet alles op groen.

## Bouwen

GitHub Actions bouwt en ondertekent bij elke push. Een release komt er wanneer `VERSION` verandert. Secrets: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` (dezelfde als Iris en Doxa).
