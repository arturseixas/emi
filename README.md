# Emi

Assistente pessoal com IA local para Android. O Emi indexa fotos, prints, PDFs, documentos, áudios, notas e conversas do WhatsApp, responde perguntas citando o arquivo de origem e executa tarefas (arquivos, pesquisa na web, email, WhatsApp, agenda, alarmes e lembretes). A indexação e os modelos rodam no aparelho, sem PC, VPS, Termux ou serviço em nuvem.

Aparelho alvo: **Pixel 10 Pro** (Tensor G5, 16 GB). Requer Android 13 ou mais novo, processador arm64.

| Chat com Markdown e fonte | Ligar fonte pelo chat | Tema claro | Caixa › WhatsApp (claro) |
|---|---|---|---|
| ![](docs/screenshots/14_chat_markdown.png) | ![](docs/screenshots/15_chat_ligar_prints.png) | ![](docs/screenshots/16_claro_chat.png) | ![](docs/screenshots/17_claro_whatsapp.png) |
| **Chat vazio** | **Confirmação de envio** | **Busca** | **Sistema › Modelos** |
| ![](docs/screenshots/01_chat_vazio.png) | ![](docs/screenshots/03_chat_confirmar_envio.png) | ![](docs/screenshots/04_busca.png) | ![](docs/screenshots/10_sistema_modelos.png) |

As capturas são das telas reais do app, renderizadas nos testes (Robolectric) com dados de teste. Outras estão em [`docs/screenshots`](docs/screenshots).

O que foi testado, o que não foi e o que falta: **[TESTES.md](TESTES.md)**.

### Novidades da 0.2.1 (visual)

Revisão da interface para tirar os vícios típicos de interface gerada por IA, usando o Nothing OS como referência:

- **Cor com função.** O laranja que aparecia em tudo deu lugar a preto, branco e cinzas, com um único vermelho reservado para a ação principal (enviar) e para o que está ativo agora (gravando, gerando). Etiquetas não usam mais cores de arco-íris: estado aparece por preenchimento (branco = ligado, como nos blocos do Nothing).
- **Tipografia.** Space Grotesk e Space Mono, comuns em telas geradas por IA, foram trocadas por Geist e Geist Mono (a família de texto do Nothing OS atual). A matriz de pontos (Doto) ficou só nos títulos de tela e números grandes. Botões e rótulos deixaram de ser maiúsculos e em negrito.
- **Sem contornos e sem enfeite.** Cartões, campos e botões são blocos preenchidos sem borda; o fundo de grade de pontos e as linhas divisórias saíram.
- **Sem mascote e sem ✨.** O rostinho virou um glifo de pontos que pulsa enquanto o modelo pensa; o ícone de "brilho" de IA virou ícones que dizem a função (seta de enviar, play para testar, linhas para resumir). O ícone do app segue o mesmo glifo.
- **Textos mais curtos.** Frases de reassurance repetidas ("tudo fica no seu celular" em toda tela) e explicações longas foram cortadas; o detalhe ficou onde a decisão acontece.
- **Tema claro.** O app segue o tema do sistema (antes era só escuro).

### Novidades da 0.2.0

- **Markdown no chat**: negrito, itálico, listas, títulos, citações, tabelas, código e links aparecem formatados (sem `**` e `*` soltos). Só ficam as citações [n] que têm fonte de verdade; tocar nelas abre a fonte.
- **O app busca antes de o modelo responder.** Antes, o modelo decidia sozinho se ia procurar e muitas vezes não procurava. Agora o Emi identifica o tipo do pedido (arquivos e prints, WhatsApp, email ou conversa), faz a busca e entrega ao modelo os resultados numerados e o que não deu para ver (fonte desligada, sem permissão, itens ainda não lidos).
- **Pedidos como "último Pix nos meus prints" e "print do Instagram"** são entendidos: tipo de fonte, "último/mais recente", períodos ("ontem", "semana passada", "em março"), variações de palavras ("enviei", "comprovantes") e o app do print (palavras típicas do Instagram, WhatsApp, Nubank, iFood…).
- **Leitura rápida ao perguntar**: se a pergunta é sobre prints ou fotos, o Emi lê na hora (OCR) até 12 imagens recentes que ainda não tinham sido lidas. Pode ser desligado em Sistema › Indexação.
- **WhatsApp**: com o acesso às notificações liberado, a captura já começa ligada e as mensagens que estão na barra de notificações entram na hora. Perguntas como "qual foi a última mensagem que me mandaram?" ou "o que minha mãe falou?" leem as mensagens guardadas, da mais recente para a mais antiga. Se falta algo, o Emi diz exatamente o quê.
- **Cartões que resolvem**: se a fonte está desligada ou falta permissão, o chat mostra "Ligar Prints" (pede a permissão na hora e refaz a pergunta) ou "Liberar acesso às notificações".
- Correções: o modelo não diz mais "não tenho acesso"; o contexto respeita o limite de cada modelo (4096 tokens no NPU); a resposta parcial fica salva quando você interrompe; resumos da Caixa e o chat não brigam mais pelo modelo; o aviso "sem modelo" some depois do download; espaço livre para downloads calculado como o Android calcula.

---

## 1. Instalar

1. Copie [`dist/Emi-0.2.1.apk`](dist/Emi-0.2.1.apk) para o celular. SHA-256: `278d7f6cc593bead6cc6b67e4b36073fc56d7c66aaecc90282f5e3a57a2f9405`. Se uma versão anterior já estiver instalada, instale por cima: mesma chave, os dados e modelos baixados continuam.
2. Abra o arquivo no app Arquivos e permita "instalar apps desconhecidos" para ele quando o Android pedir.
3. O Play Protect pode avisar que o app não é conhecido (ele não está na Play Store). Toque em "Mais detalhes" › "Instalar mesmo assim".

O APK é assinado com a chave de release do projeto (certificado SHA-256 `0f5b6a5436aa20c58180158c14641eeaa01d9159dcee8191240b1c155026eb8d`). Atualizações precisam ser assinadas com a mesma chave (veja a seção 8).

## 2. Primeira configuração

Nada é pedido na instalação. Cada permissão aparece quando você usa a função correspondente.

### 2.1 Modelos (Sistema › Modelos)

Os modelos são baixados **dentro do app**, direto do Hugging Face, de um commit fixo, e conferidos por SHA-256 antes de serem usados. O download continua em segundo plano (com notificação), retoma de onde parou e por padrão só usa Wi-Fi.

| Função | Modelo | Tamanho | Onde roda | Precisa? |
|---|---|---|---|---|
| Chat, resumos, sugestões | **Gemma 4 E4B** (recomendado) | 3,66 GB | GPU, com reserva na CPU | Sim (um dos três) |
| | Gemma 4 E2B | 2,59 GB | GPU ou CPU, mais leve | |
| | Gemma 4 E2B · NPU Tensor G5 | 3,21 GB | NPU do Tensor G5 (experimental) | |
| Busca por significado e por imagem | **EmbeddingGemma 2 texto+imagem 440M** (recomendado) | 388 MB | GPU, com reserva na CPU | Opcional: sem ele a busca é só por palavras |
| | EmbeddingGemma 2 440M · NPU Tensor G5 | 559 MB | NPU do Tensor G5 | |
| Transcrição de áudio | **Whisper base q5_1** (recomendado) | 60 MB | CPU | Opcional: sem ele os áudios não são indexados |
| | Whisper small q5_1 | 190 MB | CPU, mais preciso e mais lento | |

Para o pacote recomendado completo são cerca de 4,1 GB. Se você já tiver um desses arquivos, use "Importar arquivo": o nome e o hash precisam bater com o catálogo.

O arquivo para NPU tem o contexto fixado na compilação (4096 tokens): com ele o Emi manda menos fontes e menos histórico por pergunta. Com o E4B/E2B na GPU ou CPU o contexto é de 8192 tokens.

Em **Processador** você escolhe Auto, NPU, GPU ou CPU. No Auto, arquivos compilados para o Tensor G5 usam o NPU; os demais tentam a GPU e caem para a CPU se a GPU falhar. O botão **Testar modelo** carrega o modelo, gera uma frase e mostra em qual processador rodou e quanto tempo levou.

### 2.2 Indexação (Sistema › Indexação)

Ligue as fontes que quiser indexar:

- **Fotos** e **Prints**: pede acesso a fotos. Se você escolher "só as selecionadas", o Emi vê só essas e avisa.
- **Gravações de áudio**: pede acesso a áudio. Músicas são ignoradas.
- **Pastas escolhidas**: abre o seletor de pastas do Android. PDFs, DOCX, TXT, MD, CSV e áudios dessas pastas entram no índice.

A varredura (achar arquivos novos) é leve e roda na hora. A leitura pesada (OCR, PDFs, transcrição e vetores) **só roda com o celular carregando**. "Ler pendentes" agenda essa leitura, que começa quando você ligar o carregador. A cada 6 horas, carregando, o Emi procura arquivos novos sozinho.

**Leitura rápida ao perguntar** (ligada por padrão): quando você pergunta sobre prints ou fotos, o Emi lê na hora até 12 imagens recentes ainda não lidas (no máximo ~9 s), mesmo fora da tomada, para responder sobre o print que você acabou de tirar. O resto continua esperando o carregador. Desligue se preferir que nada seja lido fora da tomada.

Se você perguntar sobre uma fonte desligada, o chat mostra um cartão para ligá-la: a permissão é pedida nesse toque e a pergunta é refeita.

Desligar uma fonte tira os itens dela do índice na próxima varredura. Nada é apagado do celular.

### 2.3 Gmail (Sistema › Email)

1. Ative a verificação em duas etapas na sua conta Google.
2. Crie uma **senha de app** em https://myaccount.google.com/apppasswords (o botão "Criar senha de app" abre a página).
3. Digite o email e a senha de app nessa tela. O Emi testa a conexão (IMAP) antes de guardar.

A senha é digitada só nessa tela e fica cifrada com uma chave do Android Keystore. Ela nunca é pedida nem mostrada no chat. Para revogar, toque em Remover e apague a senha de app na página do Google.

### 2.4 WhatsApp (Caixa › WhatsApp)

- **Guardar mensagens das notificações**: toque em "Liberar acesso" e ative o Emi no "Acesso a notificações" do Android. Liberar o acesso já liga a captura (a chave serve para pausar). Só o texto das notificações do WhatsApp é guardado, no celular. As notificações que já estão na barra entram assim que o acesso é liberado.
- O WhatsApp só mostra notificação quando ele está fechado e a conversa não está silenciada; o que você lê com o WhatsApp aberto não passa pelo Emi. Para o histórico, use a importação.
- **Importar conversa exportada**: no WhatsApp, abra a conversa › ⋮ › Mais › Exportar conversa › Sem mídia, e escolha o Emi (ou salve o arquivo e use "Importar .txt ou .zip").

### 2.5 Lembretes (Caixa › Lembretes)

Os lembretes do Emi usam notificação. Libere notificações e, para que toquem na hora exata, "Alarmes e lembretes" (o app mostra os botões quando falta algo).

## 3. Como usar

- **Emi (chat)**: pergunte em linguagem natural ("quanto foi o pix da imobiliária?", "qual o valor do último Pix nos meus prints?", "me mostra o último print do Instagram", "qual foi a última mensagem que me mandaram?", "o que minha mãe falou ontem?", "o que ficou combinado na reunião de terça?"). Antes de responder, o Emi busca no lugar certo e mostra o que fez ("› Buscou no celular: prints, mais recentes primeiro, com \"pix\""). A resposta cita as fontes como [1], [2]; toque na fonte para abrir o arquivo, a nota, o email ou a conversa. Peça tarefas: "crie um PDF com...", "anota que...", "me lembra amanhã às 9h de...", "marca dentista sexta 14h", "responde o email do João dizendo que aceito", "sugere uma resposta pra minha mãe no WhatsApp".
- **WEB**: o botão no chat libera a pesquisa no DuckDuckGo naquela conversa. Sem ele, nada vai para a internet.
- **Busca**: procura no índice por palavras e, com o EmbeddingGemma 2, por significado e pelo conteúdo visual das fotos. Filtros por tipo.
- **Arquivos**: notas locais e arquivos TXT, MD, CSV, DOCX e PDF criados pelo Emi em `Documentos/Emi`.
- **Caixa**: Gmail (ler, buscar, resumir, rascunhar e enviar), WhatsApp (conversas, sugestões, abrir a mensagem pronta) e lembretes.
- **Compartilhar**: em qualquer app, Compartilhar › Emi manda um texto (perguntar ou salvar como nota), um arquivo (indexar) ou uma conversa exportada do WhatsApp (importar).

## 4. Regras de privacidade e segurança, e como foram implementadas

| Regra | Implementação |
|---|---|
| Indexação e modelo rodam no aparelho | OCR (ML Kit no aparelho), PDF (PdfBox/PdfRenderer), DOCX, Whisper (whisper.cpp nativo), EmbeddingGemma 2 e Gemma 4 (LiteRT-LM), índice em SQLite com sqlite-vec. Nenhuma dessas etapas usa rede. |
| Só sai para a internet o que a função exigir, e o app registra | Só três coisas usam rede: download de modelos (Hugging Face), pesquisa na web (DuckDuckGo e páginas abertas) e Gmail (IMAP/SMTP). Todas passam por um registro local que mostra destino, método, finalidade, bytes e status em **Sistema › Registro de saída**. Backup na nuvem do Android desativado. Tráfego sem TLS bloqueado. |
| Enviar, apagar ou sobrescrever exige confirmação | Email, apagar arquivo/nota/conversa e sobrescrever arquivo só acontecem depois de um diálogo de confirmação com o conteúdo. O modelo só consegue propor um cartão; quem executa é o seu toque. |
| Texto de emails, mensagens, sites e arquivos é dado | Todo conteúdo externo vai ao modelo dentro de delimitadores de dados, com tokens de controle removidos e marcação de frases que parecem instruções. O prompt do sistema proíbe obedecer o que está dentro. Ações propostas depois de ler conteúdo externo mostram um aviso; destinatários de email que só apareceram em conteúdo externo são destacados; abrir app nessa situação vira cartão em vez de abrir direto. |
| Senhas cifradas com chave do Keystore | AES-GCM com chave AES-256 gerada no Android Keystore (não exportável). A senha nunca está no código, nos logs nem no chat. |
| Indexação pesada só carregando | O trabalho pesado do WorkManager exige carregador e armazenamento disponível. Exceção que você controla: a "Leitura rápida ao perguntar" lê até 12 imagens recentes na hora da pergunta (Sistema › Indexação, pode desligar). |
| Permissão pedida quando a função for usada | Fotos, áudio, notificações, acesso a notificações, alarmes exatos e pastas são pedidos no momento em que você liga a função, inclusive pelo cartão do chat ("Ligar Prints", "Liberar acesso"). |
| WhatsApp sem API não oficial nem resposta automática | O Emi lê só notificações (com sua permissão) e exportações. Para responder, abre o WhatsApp com o texto pronto (link oficial wa.me quando há telefone; senão abre a conversa com o texto copiado ou a folha de compartilhar). O envio é sempre o seu toque no botão Enviar do WhatsApp. |
| Pesquisa na web: cache, limite, sem contornar bloqueio | Versão HTML do DuckDuckGo (Lite como reserva se a rede falhar), parser isolado no módulo `websearch` com testes. Cache de 6 h para buscas e 24 h para páginas; no mínimo 4 s entre buscas e no máximo 30 por hora. Se vier CAPTCHA ou bloqueio, o Emi não tenta de novo: avisa e oferece abrir a busca no navegador. |
| Leitura de email não marca como lido | A pasta é aberta em modo somente leitura (EXAMINE) e o corpo é baixado com BODY.PEEK. Há teste automatizado que verifica isso. |

## 5. Pilha e compatibilidade (verificado em dezembro de 2026)

- Kotlin 2.5, Jetpack Compose (BOM 2026.12.00), AGP 9.5, WorkManager 2.12, DataStore.
- **LiteRT-LM 0.20.1** (`com.google.ai.edge.litertlm:litertlm-android`) com o runtime de NPU do Google Tensor (`litert-npu-runtime-google-tensor 2.4.1`).
- Modelos do Hugging Face `litert-community` (formato `.litertlm` para Android). Só o **Gemma 4 E2B** e o **EmbeddingGemma 2** têm versões compiladas para o NPU do Tensor G5; o E4B roda na GPU (ou CPU). Os arquivos `-gpu.litertlm` desses repositórios são para Web e não são usados.
- EmbeddingGemma 2 com os prefixos de tarefa do model card (`task: search result | query: …` e `title: … | text: …`), vetores de 768 dimensões.
- ML Kit Text Recognition 16.0.1 (alfabeto latino, no aparelho).
- whisper.cpp 1.9.6 compilado no app (NEON, dotprod e fp16), com modelos ggml quantizados q5_1.
- SQLite 3.54.1 (androidx.sqlite bundled) com sqlite-vec 0.1.9 compilado no app; se a extensão não carregar, a busca vetorial cai para varredura em Kotlin.
- Todas as bibliotecas nativas estão alinhadas a 16 KB (exigência das versões novas do Android).
- Fontes Doto, Geist e Geist Mono (SIL OFL 1.1) embutidas no app; licenças em `app/src/main/assets/licenses`.

## 6. Estrutura do código

```
websearch/  Cliente e parser do DuckDuckGo HTML, leitor de páginas, cache e limitador (JVM puro, com testes)
core/       Banco e esquema, índice e busca híbrida (FTS5 + vetores), leitor de pedidos (QueryParser) e roteador de
            intenção, Markdown, políticas do agente, conteúdo não confiável,
            cliente Gmail IMAP/SMTP, parser do WhatsApp, DOCX, CSV, chunker, áudio PCM (JVM puro, com testes)
app/        App Android: UI em Compose, LiteRT-LM, EmbeddingGemma, Whisper (JNI), OCR, extratores, indexador,
            WorkManager, gerenciador de modelos, arquivos, email, WhatsApp, ações e testes Robolectric
third_party/ sqlite-vec, cabeçalhos do SQLite e whisper.cpp (código-fonte, compilados pelo CMake do app)
```

## 7. Compilar a partir do código

Requisitos: JDK 17 ou mais novo (testado com 21), Android SDK com `platforms;android-37.2`, `build-tools;36.0.0`, `ndk;28.2.13676358` e `cmake;3.31.6`.

```bash
echo "sdk.dir=/caminho/do/android-sdk" > local.properties
./gradlew :app:assembleDebug            # APK de depuração (app.emi.debug)
./gradlew :app:assembleRelease          # APK de release; assina se existir keystore/keystore.properties
./gradlew :core:test :websearch:test :app:testDebugUnitTest   # todos os testes
./gradlew :app:recordRoborazziDebug     # regenera as capturas de tela em app/build/outputs/roborazzi
./gradlew :app:lintDebug
```

## 8. Chave de assinatura

`keystore/emi-release.jks` e `keystore/keystore.properties` (com a senha) **não** estão no repositório e foram entregues à parte. Guarde os dois em lugar seguro: sem eles não é possível publicar uma atualização que instale por cima da versão atual (seria preciso desinstalar e perder os dados do app). Para compilar assinado, coloque os dois arquivos em `keystore/`.
