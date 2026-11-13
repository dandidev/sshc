# Hogyan fog működni az sshc

Ez a célszerkezet történetként: a részei, ki miről dönt, és mi történik, amikor valaki csatlakozik, ír, újra belép, majd elmegy. Ez nem a mai program, azt a [how-it-works.md](how-it-works.md) írja le. Az osztályok rajza a [classes.md](classes.md)-ben van, a „TARGET” fejezetben. A nevek javaslatok, amíg el nem döntöd őket.

## A részek

A program négy részből áll, és mindegyik egy dolgot tud.

- **Az `ssh`** mindent tud, ami SSH. Figyeli a portot, beengedi a klienseket, végigviszi a loginjukat a nyilvános szerverhez szükséges szabályokkal, és egyetlen helyen számolja az összes kapcsolatot IP-cím szerint. Ha egy login kész, átadja a kapcsolatot: ki lépett be (`username`, `fingerprint`, `clientIp`), mit küld, mi vár arra, hogy beférjen a window-jába, és hogyan ér véget a kapcsolat. A chatről nem tud semmit.
- **A `terminal`** egy ember képernyőjét és billentyűzetét ismeri. Byte-ok jönnek be, teljes sorok mennek ki. Szöveg megy be, és a gépelt sor fölé kerül, a szélességre tördelve, vagy rlwrap módon. A `/width` és a `/rlwrap` az ő parancsa. Se a chatről, se az SSH-ról nem tud.
- **A `chat`** a chatet ismeri. A `Chat` a tagjait a kulcsuk fingerprintje szerint ismeri, kulcsonként egy tagot. Nála vannak az egész chatre szóló szabályok: milyen név engedélyezett, szabad-e egy nick, milyen színek vannak. A `Room` tudja, ki van benne, és ki mit kap. Amit egy tag lát, az mind esemény, a saját parancsaira adott válaszok is. Se az SSH-ról, se a terminálokról nem tud.
- **A program** összerakja a hármat, és vigyáz a szerverre. Ő futtatja az egyetlen loopot, kapcsolatonként egy sessiont tart, eldönti, ki csatlakozhat és hány üzenetet küldhet valaki, és ő írja a logot.

Ugyanazt az embert három szinten látjuk. Az `ssh` számára **kapcsolat**, ami addig él, amíg a hálózati kapcsolat. A program számára **session**, ami a kapcsolatot egy terminállal és egy taggal köti össze, és szintén a kapcsolatig él. A chat számára **tag**, maga a személy, aki túléli az egyes kapcsolatokat.

## Ki miről dönt

- **A `Room`** dönti el, ki kap meg egy eseményt. Egy üzenetet mindenki a szobában, kivéve a küldőt; egy belépést, távozást vagy névváltást mindenki.
- **A `Chat`** dönt a nevekről és a színekről az egész chatre, és ő adja egy tagnak azokat az eseményeket, amik csak neki szólnak: „foglalt a név”, a súgó, egy ismeretlen parancs.
- **A `terminal`** dönti el, hogyan néz ki a szöveg egy képernyőn, és mi számít egy sornak.
- **Az `ssh`** dönt mindenről, ami a loginhoz és a kapcsolathoz tartozik: a szabályairól, a korlátairól, arról, milyen sorrendben jelez a libssh, és a kilépés lépéseiről.
- **A program** dönti el, ki csatlakozhat (`Admission`), hány üzenetet küldhet valaki (`FloodGuard`), és mikor és miért ér véget egy session. Ő írja a logot is (`ServerLog`), saját threaden, mert a stdout blokkolhat.
- **A loop** csak az időzítésről dönt: melyik sessiont melyik körben szolgálja ki. Szabályokat nem ismer.

## Valaki csatlakozik

1. Alice beírja: `ssh -T -p 2222 alice@server`. A loop az `SshServer.poll`-ban vár, és ez felébreszti.
2. Az `ssh` megkérdezi a program `Admission`-jét, elindulhat-e Alice, és odaadja neki a számokat az egyetlen kapcsolattáblájából: hány kapcsolat van összesen, és hány jön Alice címéről.
3. Az `ssh` végigviszi a loginját: key exchange, csak public key, session channel és shell, pty nélkül, 60 másodperc alatt, legfeljebb 20 próbálkozással. Amikor a kulcsa bizonyított, szól a program `ServerLog`-jának, ami kiírja a `Connect` sort.
4. A következő `poll` új kapcsolatként adja vissza Alice kapcsolatát.
5. A `Sessions.open` megkéri a chatet, hogy engedje be. A chat ellenőrzi a nevét. Ha a névben olyan van, amire egy terminál reagálhat, elutasítja: Alice megtudja az okot, a kapcsolata 1-es exit status-szal zárul, a logba `Drop;INVALID_NAME` kerül.
6. A neve rendben van. A chat megkeresi a kulcsához tartozó tagot, vagy újat hoz létre: megtisztított, egyedivé tett nickkel és egy színnel. A program létrehoz neki egy `ClientSession`-t, a kapcsolatával, egy új terminállal és a tagjával.
7. A tagja belép a `#main` szobába. A szoba szól mindenki másnak, hogy belépett, a chat pedig üdvözli Alice-t. A terminálja ezt megjeleníti, a promptjával együtt.

## Egy üzenet útja

Alice beírja, hogy `hi`, és Entert nyom. Bob is a szobában van.

1. A terminálja elküldi a teljes sort. A loop várakozása közben a libssh átadja a byte-okat az `ssh`-nak, ami eltárolja őket, és feljegyzi, hogy Alice kapcsolatának inputja van.
2. A `poll` Alice kapcsolatát az inputtal rendelkezők között adja vissza. A sessionje a `read()`-del kiveszi a byte-okat, és odaadja a termináljának, ami teljes sorokat csinál belőlük. A `/width`, a `/rlwrap` és a terminál saját válaszai ott meg is állnak.
3. A session odaadja a sort a `CommandParser`-nek, ami megmondja, hogy ez üzenet, nem parancs.
4. Üzenet esetén a session megkérdezi a `FloodGuard`-ot, ami Alice fingerprintje szerint számol: 8 üzenetet küldhet egyszerre, utána másodpercenként egyet.
5. A session odaadja a chatnek, és a szoba szabálya szerint ez mindenkinek szól, kivéve Alice-t. Bob tagja kap egy „said” eseményt, és jelez a loopnak.
6. Ugyanabban a körben, az input után a loop kiszolgálja azokat a sessionöket, amelyek tagjának eseménye van. Bob sessionjében a `ChatView` stílusos szöveggé alakítja az eseményt, Bob terminálja a gépelt sora fölé teszi, és bekerül a kapcsolata kimenetébe.
7. Csak ezután, az input feldolgozásán kívül küld ki minden session annyit, amennyit a window-ja befogad. A küldés lefuttathatja a libssh poll-ját, ezért sosem történik input feldolgozása közben.

## Valaki újra belép

Alice laptopja elaludt, és újra csatlakozik, mielőtt a szerver ezt észrevette volna. Az új belépés nyer: a régi sessionje „logged in from elsewhere” üzenettel lezárul, a chat pedig a kulcsa alapján megtalálja ugyanazt a tagot. A nickje, a szobái és a beszélgetései megmaradnak, kap egy új terminált, és a többiek nem látják se kilépni, se belépni.

## Valaki elmegy

- **Alice kilép** a `/quit`-tel vagy a Ctrl-D-vel, ami az input végeként jut el a szerverhez. A sessionje szól a kapcsolatnak, hogy lépjen ki: exit status 0, a kimenet vége, és egy kérés, hogy a kliens zárjon. Az `ssh` 2 másodpercet ad a kliensnek, utána a kapcsolat mindenképp véget ér. A tagja minden szobából kilép, és ezt mindenki megtudja.
- **Megszakad a kapcsolata.** Erről nem jön jelzés, ezért a loop 500 ezredmásodpercenként minden sessionnel megnézeti, véget ért-e a kapcsolata. Ha Alice-é véget ért, a tagja minden szobából kilép.
- **Megszeg egy szabályt:** túl sok üzenet egymás után, túl sok input, vagy nem olvassa a kimenetét. Ha van mit mondani, megtudja az okot, a tagja minden szobából kilép, és a logba egy `Drop` sor kerül az okkal.
- **Leáll a szerver.** Minden session megmondja a gazdájának, hogy „server shutting down”, és lezárul.

## A védelmek, mindegyik egy helyen

- **Ki csatlakozhat:** a program `Admission`-je, az `ssh` egyetlen táblájának számaival. Legfeljebb 256 kapcsolat, egy címről 16, és egy címről egyszerre 20 új, utána 5 másodpercenként egy.
- **A login korlátai:** az `ssh`-ban. Csak public key, 60 másodperc, 20 próbálkozás, körönként 16 SSH message, pty nélkül.
- **A kapcsolat tárai:** az `ssh`-ban. Legfeljebb 64 KiB feldolgozatlan input és 256 KiB ki nem küldött kimenet. Ha valamelyik betelik, a session véget ér.
- **A név:** a chat `NickPolicy`-je. Ami egy terminálra hathat, azt elutasítja, a nicket megtisztítja, és az egész chatben egyedi.
- **Hány üzenet:** a program `FloodGuard`-ja. Egy szabály mindenkire, és fingerprintenként egy számláló, így egy újrabelépés nem nullázza le.

## Miért egy loop

Az egész szerverre egy loop van, egy threaden, akárhány szoba lesz. A libssh minden sessiont és a közös várakozást egy threadről engedi használni, így semmihez nem kell lock. Vannak események, amik több szobát is érintenek, például a leállítás értesítése. És eddig egy thread elég volt: egy 60 userrel futott load run a kézbesítések 95%-át 7 ms alatt tartotta. Csak a lognak van saját threadje, mert a stdout-ra írás blokkolhat.
