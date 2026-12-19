// PenBridge server: turns an Android tablet with a stylus (e.g. Galaxy Tab S7
// + S Pen) into a pressure-sensitive graphics tablet for this PC.
package main

import (
	"bufio"
	_ "embed"
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"strings"
	"syscall"

	"penbridge/core"
	"penbridge/inject"
	"penbridge/protocol"
)

const version = "1.0.0"

// NOTICES.txt holds the licenses of PenBridge and of the third-party code
// compiled into this executable (Go runtime, golang.org/x/sys).
//
//go:embed NOTICES.txt
var notices string

func main() {
	setupConsole()
	port := flag.Int("port", protocol.DefaultPort, "porta TCP/UDP")
	name := flag.String("name", "", "nome del PC mostrato sul tablet (predefinito: nome host)")
	localOnly := flag.Bool("local-only", false, "ascolta solo su 127.0.0.1 per adb reverse, senza UDP e ricerca in rete")
	noPIN := flag.Bool("no-pin", false, "non chiedere il PIN di associazione (sconsigliato su reti condivise)")
	dryRun := flag.Bool("dry-run", false, "non muovere nulla: stampa solo gli eventi ricevuti (test)")
	feedback := flag.String("feedback", "default", "Windows: cursore/feedback della penna: default | indirect | none")
	adbFlag := flag.String("adb", "auto", "percorso di adb per la connessione USB, oppure 'off'")
	reset := flag.Bool("reset-pairing", false, "dimentica tutti i tablet associati e genera un nuovo PIN")
	verbose := flag.Bool("v", false, "log dettagliato")
	licenses := flag.Bool("licenses", false, "mostra le licenze di PenBridge e del codice di terze parti incluso")
	flag.Parse()
	if *licenses {
		fmt.Print(notices)
		return
	}

	logger := log.New(os.Stdout, "", log.Ltime)
	fail := func(format string, a ...any) {
		fmt.Printf("\nERRORE: "+format+"\n", a...)
		pauseIfDoubleClicked()
		os.Exit(1)
	}

	store, err := core.OpenStore("")
	if err != nil {
		fail("%v", err)
	}
	if *reset {
		if err := store.ResetPairings(); err != nil {
			fail("%v", err)
		}
		fmt.Println("Associazioni cancellate. Nuovo PIN:", store.CurrentPIN())
	}

	var inj inject.Injector
	if *dryRun {
		inj = inject.NewDryRun(os.Stdout)
	} else {
		inj, err = inject.New(inject.Options{Feedback: *feedback})
		if err != nil {
			fail("%v", err)
		}
	}

	monitors := inj.Monitors()
	srv := core.New(core.Config{Port: *port, Name: *name, RequirePIN: !*noPIN, LocalOnly: *localOnly, Verbose: *verbose}, inj, store, logger)
	if err := srv.Start(); err != nil {
		fail("%v", err)
	}

	fmt.Println("==============================================================")
	fmt.Printf(" PenBridge %s — il tuo tablet diventa una tavoletta grafica\n", version)
	fmt.Println("==============================================================")
	fmt.Printf(" Uscita penna : %s\n", inj.Name())
	host, _ := os.Hostname()
	if *name != "" {
		host = *name
	}
	fmt.Printf(" Nome PC      : %s   (porta %d)\n", host, *port)
	if *localOnly {
		fmt.Println(" Solo locale  : 127.0.0.1 (adb reverse), accesso dalla rete disattivato")
	} else if ips := core.LocalAddresses(); len(ips) > 0 {
		fmt.Printf(" Indirizzo IP : %s\n", strings.Join(ips, ", "))
	}
	if !*localOnly && !*noPIN {
		fmt.Printf(" PIN          : %s   (richiesto solo la prima volta, via Wi-Fi)\n", store.CurrentPIN())
	}
	for i, m := range monitors {
		p := ""
		if m.Primary {
			p = " (principale)"
		}
		fmt.Printf(" Schermo %d    : %dx%d @ %d,%d%s\n", i+1, m.W, m.H, m.X, m.Y, p)
	}
	if *adbFlag != "off" {
		adb := *adbFlag
		if adb == "auto" {
			adb = core.FindADB()
		}
		if adb != "" {
			fmt.Printf(" USB          : adb trovato, collega il tablet col cavo (debug USB attivo)\n")
			go srv.RunADBReverse(adb)
		} else if *localOnly {
			fmt.Println(" USB          : adb non trovato. Installa Android SDK Platform-Tools e riavvia il server.")
		} else {
			fmt.Printf(" USB          : adb non trovato (opzionale, vedi README). Wi-Fi e tethering USB funzionano comunque.\n")
		}
	}
	fmt.Println("--------------------------------------------------------------")
	fmt.Println(" In attesa del tablet... (chiudi la finestra o Ctrl+C per uscire)")
	fmt.Println()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, os.Interrupt, syscall.SIGTERM)
	<-sig
	fmt.Println("Chiusura...")
	srv.Close()
}

// pauseIfDoubleClicked keeps the console open on error when the program was
// started from Explorer, so the message can be read.
func pauseIfDoubleClicked() {
	if !startedFromExplorer() {
		return
	}
	fmt.Println("Premi Invio per chiudere.")
	bufio.NewReader(os.Stdin).ReadString('\n')
}
