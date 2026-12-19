# Codice di terze parti, crediti e licenze

PenBridge è distribuito con licenza **BSD 3-Clause** (vedi [LICENSE](LICENSE)).
Questo file elenca tutto il codice di terze parti che il progetto usa e i progetti consultati, e spiega perché ogni licenza è compatibile.

## 1. Codice di terze parti incluso nei programmi distribuiti

| Componente | Versione | Licenza | Dove finisce | Obblighi e come li rispettiamo |
|---|---|---|---|---|
| Libreria standard e runtime di Go (The Go Authors) | toolchain 1.26 | BSD 3-Clause | dentro gli eseguibili del server | riprodurre copyright e licenza: testo qui sotto, in `server/NOTICES.txt` e stampato da `PenBridge-Server -licenses` |
| [golang.org/x/sys](https://pkg.go.dev/golang.org/x/sys) (The Go Authors) | v0.51.0 | BSD 3-Clause | dentro gli eseguibili del server | come sopra |
| [Kotlin Standard Library](https://github.com/JetBrains/kotlin) (JetBrains s.r.o. e contributori) | 2.1.21 | Apache 2.0 | dentro l'APK | fornire copia della licenza e attribuzione: schermata *Impostazioni › Licenze open source* nell'app (`android/app/src/main/assets/licenses.txt`) e testo qui sotto. Nessun file NOTICE da riportare |
| [JetBrains Java Annotations](https://github.com/JetBrains/java-annotations) | 13.0 | Apache 2.0 | APK (annotazioni di compilazione, R8 le rimuove quasi del tutto) | come sopra |

## 2. Codice di terze parti presente nel repository

| Componente | Licenza | Note |
|---|---|---|
| Gradle Wrapper (`android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/gradle-wrapper.jar`), versione 8.14.3 | Apache 2.0 | file generati da Gradle e lasciati invariati, con le loro intestazioni di licenza |

## 3. Strumenti usati solo per compilare o testare (non distribuiti)

| Strumento | Licenza |
|---|---|
| Android Gradle Plugin, Kotlin Gradle Plugin, Gradle | Apache 2.0 |
| Android SDK (piattaforma API 35, build tools) | Android Software Development Kit License Agreement: consente di sviluppare app; l'SDK non viene ridistribuito |
| JUnit 4.13.2 | Eclipse Public License 1.0 |
| Robolectric 4.14.1 (e le sue dipendenze AndroidX Test) | MIT (AndroidX Test: Apache 2.0) |
| GitHub Actions `actions/setup-go`, `actions/setup-java`, `actions/upload-artifact` | MIT |

Non finendo nei programmi distribuiti, non impongono obblighi a PenBridge.

## 4. Progetti consultati (nessun codice copiato)

Questi progetti sono stati **studiati come riferimento** durante la ricerca. **Non è stato copiato codice**: PenBridge è scritto da zero in Go e Kotlin, mentre questi progetti sono in Rust, C, Java e Kotlin con un'architettura diversa. Restano riportati come fonti.

| Progetto | Licenza | Cosa è stato consultato |
|---|---|---|
| [Weylus](https://github.com/H-M-H/Weylus) | AGPL 3.0 o successiva (contributi: BSD 3-Clause) | uso delle API Windows `CreateSyntheticPointerDevice` / `InjectSyntheticPointerInput` per la penna e configurazione di una tavoletta virtuale con uinput su Linux |
| [ZestPen (ex Drawing Tablet)](https://github.com/lemonxah/zestpen) | MIT | gestione della penna lato Android (hover, eventi storici) |
| [GfxTablet](https://github.com/rfc2822/GfxTablet) | MIT | idea originale: tablet Android come tavoletta di rete |

Poiché non c'è codice copiato, la licenza AGPL di Weylus non si applica a PenBridge. Le API e i metodi usati sono documentati pubblicamente:

- Microsoft: [InjectSyntheticPointerInput](https://learn.microsoft.com/windows/win32/api/winuser/nf-winuser-injectsyntheticpointerinput), [CreateSyntheticPointerDevice](https://learn.microsoft.com/windows/win32/api/winuser/nf-winuser-createsyntheticpointerdevice), POINTER_PEN_INFO, SendInput
- Linux kernel: documentazione di uinput (`Documentation/input/uinput.rst`) e degli eventi delle tavolette (`event-codes.rst`)
- Android: [MotionEvent](https://developer.android.com/reference/android/view/MotionEvent), `View.requestUnbufferedDispatch`, [funzioni avanzate della penna](https://developer.android.com/develop/ui/views/touch-and-input/stylus-input/advanced-stylus-features)
- Filtro One Euro: G. Casiez, N. Roussel, D. Vogel, *1€ Filter: A Simple Speed-based Low-pass Filter for Noisy Input in Interactive Systems*, CHI 2012. È stato implementato l'algoritmo descritto nell'articolo.

## 5. Compatibilità con la licenza BSD 3-Clause di PenBridge

- **BSD 3-Clause (Go, x/sys)**: stessa famiglia di licenza, compatibile. L'obbligo per le distribuzioni in forma binaria è riprodurre copyright, condizioni e disclaimer: rispettato con i file e l'opzione indicati sopra.
- **Apache 2.0 (Kotlin)**: compatibile con la BSD. Un progetto BSD può includere componenti Apache 2.0, purché nella distribuzione ci siano la copia della licenza, l'attribuzione e gli eventuali file NOTICE (assenti in queste librerie). Il codice di PenBridge resta BSD 3-Clause; le librerie Apache restano sotto la loro licenza.
- **EPL 1.0, MIT (strumenti di test)**: usati solo in fase di test, non distribuiti.
- **AGPL (Weylus)**: nessun codice incluso, quindi nessun obbligo.

## 6. Marchi

Samsung, Galaxy e S Pen sono marchi di Samsung Electronics. Windows e Windows Ink sono marchi di Microsoft. Photoshop è un marchio di Adobe. Clip Studio Paint è un marchio di Celsys. Krita è un marchio della Krita Foundation. Linux è un marchio di Linus Torvalds. PenBridge non è affiliato né approvato da nessuna di queste aziende: i nomi sono usati solo per indicare la compatibilità.

---

## Testo della licenza BSD 3-Clause di Go e golang.org/x/sys

```
Copyright 2009 The Go Authors.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are
met:

   * Redistributions of source code must retain the above copyright
notice, this list of conditions and the following disclaimer.
   * Redistributions in binary form must reproduce the above
copyright notice, this list of conditions and the following disclaimer
in the documentation and/or other materials provided with the
distribution.
   * Neither the name of Google LLC nor the names of its
contributors may be used to endorse or promote products derived from
this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

## Testo della licenza Apache 2.0 (Kotlin Standard Library, JetBrains Annotations, Gradle Wrapper)

```

                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS
```
