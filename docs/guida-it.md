# Gestore floppy DS990/1

Con Java 17 o successivo, avvia il JAR scaricato dalla
[pre-release](https://github.com/ndrpri/TI-DS990-Floppy-Manager/releases/tag/v0.1.0-alpha).

```sh
java -jar gestore-floppy-ds990.jar
```

1. **Apri immagine** legge FD800 1S/1D con catalogo 771 e FD1000 2S/2D con
   catalogo TX5. Puoi usare IMG, DSK e HFE v1.
2. **Estrai** salva i file selezionati. Scegli **Archivio DS990** per
   conservarne il tipo, i metadati e i settori da reinserire. **Dati binari**
   concatena i record logici, mantenendo il padding dei record a lunghezza fissa.
3. **Inserisci** importa un archivio `.ds990file` del filesystem di
   destinazione. Su TX5 puoi anche importare file del computer come record
   relativi a lunghezza fissa, con l’ultimo record completato da byte zero.
   Sul 771 puoi importare testo ASCII.
4. **Salva copia** scrive una nuova immagine dello stesso formato e conserva
   l’originale. Negli HFE vengono aggiornati i campi dati interessati e i
   relativi CRC.

Serve un’immagine con un catalogo inizializzato. Il catalogo 771 richiede
spazio contiguo per l’inserimento. Gli HFE protetti e quelli leggibili con
errori CRC si aprono in sola lettura.
