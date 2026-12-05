# Emi 0.2.1: o que foi testado, o que não foi e o que falta

Ambiente de desenvolvimento: contêiner Linux x86_64 na nuvem, **sem virtualização (sem /dev/kvm)**. Por isso não houve emulador Android nem aparelho físico: tudo que depende do celular rodando o app de verdade está na seção "Não testado". Por sua instrução, os modelos **não foram baixados** aqui; foram consultados só os metadados (tamanho, SHA-256 e licença) na API do Hugging Face.

## O que mudou na 0.2.1 (visual)

Revisão da interface contra uma lista de vícios típicos de telas geradas por IA, com o Nothing OS como referência. Nenhuma função mudou.

| Vício encontrado | Onde estava | Correção |
|---|---|---|
| Fonte "de IA" (Space Grotesk/Space Mono) em tudo | Títulos, botões, rótulos | Geist e Geist Mono no texto; matriz de pontos (Doto) só em títulos de tela e números grandes |
| Cor de destaque espalhada | Laranja em ícones, links, bordas, etiquetas, chaves | Preto/branco/cinzas; vermelho só na ação principal e no que está ativo agora |
| Etiquetas coloridas sem significado | Sistema, Caixa, cartões do chat | Etiquetas monocromáticas; estado por preenchimento ("em uso", "feito") e vermelho só para erro |
| Contorno em todo cartão, campo e botão | Todas as telas | Blocos preenchidos sem borda; divisórias removidas |
| Fundo decorativo | Grade de pontos atrás de todas as telas | Fundo liso |
| Mascote fofo e ícone ✨ de "IA" | Cabeçalho e estado vazio do chat, botões | Glifo de pontos que pulsa ao pensar; ícones que dizem a função; ícone do app redesenhado |
| Tudo maiúsculo e em negrito | Botões, rótulos, títulos de painel | Botões em caixa normal; rótulos em mono fino |
| Avisos em caixa colorida com borda | Banners e cartões de alerta | Bloco cinza com ícone; botão do aviso em contraste |
| Textos longos e reassurance repetida | Sistema, Caixa, Busca, Arquivos, chat | Frases cortadas para o essencial |
| Só tema escuro | App inteiro | Segue o tema do sistema (claro e escuro) |

## O que mudou na 0.2.0 e por quê

Problemas relatados no aparelho com a 0.1.0, causa encontrada e correção:

| Problema | Causa | Correção |
|---|---|---|
| Markdown aparecia cru (`**`, `*`) | O chat mostrava o texto do modelo sem formatação | Parser de Markdown (`core/text/Markdown.kt`, testado) e renderização no visual do app (`MarkdownText`) |
| Citações [5], [6] sem fonte | Fontes automáticas mal numeradas e prompt que incentivava citar | Numeração contínua por turno, só fontes reais; números sem fonte são removidos do texto |
| "Não consigo pesquisar prints do Instagram/Pix" | O modelo decidia se buscava e muitas vezes não buscava; a busca por palavras não entendia "último", "prints", nomes de apps ou variações ("enviei"); prints novos só eram lidos com o carregador | Roteador de intenção que busca **antes** do modelo; leitor de pedidos (fonte, recência, período, radicais, app); busca estruturada ordenada por data; leitura rápida de até 12 prints recentes na hora; avisos explícitos do que falta |
| "Não consegue olhar mensagens do WhatsApp" | A captura vinha desligada mesmo com o acesso liberado; a ferramenta de WhatsApp ficava escondida do modelo; notificações já presentes na barra eram ignoradas | Acesso liberado = captura ligada (a chave só pausa); ferramenta sempre disponível; leitura das notificações já presentes ao conectar; mensagens entregues ao modelo da mais recente para a mais antiga, com diagnóstico quando não há nada |
| Modelo dizia "não tenho acesso, sou um modelo de linguagem" | Prompt longo e genérico | Prompt compacto que descreve o que o app faz e proíbe essa resposta |

Outros erros encontrados na revisão e corrigidos: contexto podia estourar no NPU (4096 tokens) com o prompt de 8,5 mil caracteres (agora há orçamento por modelo e reinício da conversa antes do limite); resposta parcial se perdia ao tocar em parar; resumo da Caixa pedido durante uma resposta derrubava a conversa do chat (agora um espera o outro); liberar o modelo de embeddings durante um cálculo podia fechar o motor em uso; o chat continuava dizendo "sem modelo" depois do download; fonte desligada ou sem permissão só gerava um aviso (agora há um cartão que pede a permissão e refaz a pergunta); a tela de ajuste de notificações podia não abrir em alguns aparelhos (agora há reserva); espaço livre para download calculado de forma conservadora demais.

## Testado (automatizado, todos passando)

**101 testes**, rodados com `./gradlew :core:test :websearch:test :app:testDebugUnitTest`.

### Módulo `websearch` (20 testes, JVM)
- Parser com páginas de exemplo das versões **HTML e Lite** do DuckDuckGo: resultados orgânicos, anúncios e patrocinados ignorados, as duas versões trazem os mesmos links, link de redirecionamento `uddg=` resolvido, esquemas perigosos (`javascript:` etc.) rejeitados, página sem estrutura conhecida não vira resultado.
- Bloqueio: desafio "anomaly" (CAPTCHA) do HTML e do Lite, HTTP 403/429 e desafio Cloudflare viram "bloqueado"; com CAPTCHA o cliente **não tenta o Lite nem repete**.
- Cliente: busca por POST no HTML e grava no cache; falha de rede no HTML tenta o Lite; teto por janela recusa sem fazer requisição.
- Limitador (intervalo mínimo e teto por janela), cache com validade e chave normalizada, leitor de páginas com cache, e o registro de saída de rede gravado a cada requisição.

### Módulo `core` (51 testes, JVM)
- **Leitor de pedidos e roteador** (6), com as frases exatas das capturas enviadas: "Qual o valor do último Pix que aparece nos meus prints?", "Qual foi a última mensagem que me mandaram?", "Vamos dizer aqui do contato da minha mãe"; fonte, recência, períodos ("ontem", "semana passada", "em março"), radicais ("enviei"→"envi"), app do print, "print do WhatsApp" tratado como print, "nota fiscal" não vira nota; associação de parentesco a conversas (mãe/mamãe/mainha…) e recusa quando há empate.
- **Markdown** (5): títulos, listas aninhadas e numeradas, citações, código (inclusive bloco não fechado), tabelas, links, negrito/itálico/tachado; citações sem fonte removidas com o espaço anterior; `**` não fechado fica literal.
- **Tamanho do prompt** (1): limite para caber no contexto de 4096 tokens do NPU com folga.
- **Índice e busca** (8): busca estruturada (Pix mais recente nos prints, Instagram por palavras típicas, radical "enviei", listagem por período, período vazio e relaxamento quando a busca estrita não acha nada); SQLite real com a extensão **sqlite-vec compilada para o host**; busca híbrida (FTS5 + vetores de texto e de imagem) com e sem a extensão; item alterado volta para a fila; o que foi apagado do aparelho sai do índice; mudança de dimensão do embedding recria as tabelas; troca de modelo zera vetores e mantém a busca por palavras.
- **Agente e segurança** (10): remoção de tokens de controle e delimitadores forjados, embrulho de conteúdo externo com aviso de injeção, prompt do sistema, numeração de fontes, especificações das 18 ferramentas, política (enviar/apagar/sobrescrever exigem confirmação; WhatsApp/agenda exigem toque; web só com WEB ligado), leitura de argumentos e de chamada de ferramenta escrita no texto, rastreio de destinatário vindo só de conteúdo externo.
- **Gmail** (4) contra um servidor IMAP/SMTP local (GreenMail): listar, buscar e ler **sem marcar como lido** (com um teste de controle que prova que o teste detectaria a marcação), envio com autenticação e cabeçalho de resposta, senha errada falha e nunca aparece em `toString`.
- **WhatsApp** (7): exportações Android pt-BR (multilinha, mensagens de sistema), iOS (colchetes, segundos, caracteres invisíveis), formato americano 12 h, nome da conversa pelo arquivo, notificações em grupo com MessagingStyle, resumo e outros apps ignorados, deduplicação.
- **Formatos** (10): DOCX escrito e lido de volta (títulos, listas, tabela, acentos), DOCX inválido, Markdown, CSV (aspas, vírgulas, quebras, ponto e vírgula), divisão em trechos, reamostragem de áudio 48 kHz→16 kHz (frequência preservada, sem aliasing), WAV, datas e dias da semana, prefixos do EmbeddingGemma 2 conforme o model card.

### Módulo `app` (30 testes, Robolectric com SQLite real)
- **Fluxo do assistente** (4), sem modelo: a pergunta do Pix roteia para a busca local, acha o comprovante mais recente, avisa o que falta ler e a falta de permissão, e oferece o cartão "Ligar Prints" que refaz a pergunta; "print do Instagram" acha o print certo; WhatsApp sem acesso mostra o diagnóstico e o cartão "Liberar acesso"; "última mensagem" traz a conversa mais recente primeiro; "contato da minha mãe" acha "Mãe ❤️"; "meu pai" sem conversa lista as conversas guardadas; notificação real com MessagingStyle passa pelo serviço de notificações, é guardada, não duplica e entra na busca.
- **Ferramentas do assistente** (9): criar nota indexa e a busca local acha com fonte e conteúdo embrulhado como dado; WhatsApp, evento, alarme e lembrete viram cartões e **nada abre nem é agendado sem toque**; lembrete no passado e data inválida recusados; web desligada recusa sem tocar na rede (registro de saída vazio); editar/apagar só arquivos do Emi; email sem conta não cria rascunho nem conecta; abrir app depois de ler conteúdo externo exige toque; ferramenta desconhecida; limpeza das sugestões do modelo.
- **Importação do WhatsApp** (2): .zip exportado detectado pelo conteúdo, reimportação sem duplicar, conversa entra na busca; .txt importado; arquivo que não é conversa é recusado com mensagem clara.
- **Telas** (15, capturas em `docs/screenshots`): chat com Markdown e citação válida (sem `**` nem citação inválida na tela), cartão "Ligar Prints", chat vazio, chat com fontes e cartão de email, **diálogo de confirmação de envio**, busca com resultados e aviso de "só palavras", notas, email sem conta, lista do WhatsApp, conversa do WhatsApp, lembretes, modelos, indexação, configuração do email e registro de saída; e, no **tema claro**, o chat com fontes e a Caixa › WhatsApp.

### Build e empacotamento
- `assembleDebug` e `assembleRelease` sem erros; Android Lint sem erros (`abortOnError = true`). Os 3 avisos `TrustAllX509TrustManager` vêm de uma classe da biblioteca BouncyCastle (`bcpkix`, dependência do PdfBox) que o Emi não usa; as conexões do Emi (Gmail, DuckDuckGo, Hugging Face) usam a validação TLS padrão do Android.
- APK 0.2.1 assinado com a mesma chave da 0.1.0 e da 0.2.0 (instala por cima).
- APK de release assinado (esquema v2) e verificado com `apksigner verify`; `zipalign -c -P 16` aprovado.
- Todas as 12 bibliotecas nativas arm64 com segmentos alinhados a 16 KB (verificado com `llvm-readelf`).
- Manifesto conferido com `aapt2`: minSdk 33, targetSdk 36, só arm64, permissões esperadas.
- URLs, tamanhos e SHA-256 dos 7 modelos conferidos nos commits fixados do Hugging Face.

## Não testado

Nada abaixo foi executado, porque exige o app rodando num Android de verdade:

- **Instalação e abertura no Pixel 10 Pro** (ou em qualquer aparelho).
- **LiteRT-LM no aparelho**: carregar o Gemma 4, gerar texto, chamadas de ferramenta, e a troca NPU → GPU → CPU quando um falha. A qualidade das chamadas de ferramenta do Gemma 4 E4B no aparelho também não foi avaliada (o app tem uma reserva que reconhece a chamada escrita no texto).
- **NPU do Tensor G5** com os arquivos `_Google_Tensor_G5` (marcado como experimental no app).
- **EmbeddingGemma 2** gerando vetores de texto e de imagem.
- **Whisper**: a biblioteca JNI foi compilada e os símbolos conferidos, mas nenhuma transcrição foi feita (nem a decodificação de áudio pelo MediaCodec).
- **OCR do ML Kit**, extração de PDF com PdfBox e OCR de páginas escaneadas com PdfRenderer.
- **Download dos modelos** pelo app (WorkManager, retomada, verificação SHA-256, importação de arquivo).
- **Varredura** de fotos, prints e áudios pelo MediaStore e de pastas pelo seletor de pastas.
- **WorkManager** com a restrição de carregador e o agendamento a cada 6 horas.
- **Android Keystore** cifrando a senha de app (o Robolectric não emula o Keystore).
- **Gmail real** (só contra o servidor local de teste) e **DuckDuckGo real** (o parser foi testado com páginas de exemplo; nenhuma busca real saiu do app).
- **Leitor de notificações do WhatsApp num aparelho real** (o serviço foi testado no Robolectric com uma notificação MessagingStyle; o formato que o WhatsApp atual publica não pôde ser conferido) e abertura do WhatsApp com a mensagem.
- **Respostas do Gemma 4 com o novo prompt**: o caminho até o modelo (busca, fontes, avisos, cartões) foi testado, mas não a resposta escrita pelo modelo.
- **Leitura rápida ao perguntar** com o OCR real (tempo por imagem no Tensor G5).
- Abrir a agenda e o Relógio preenchidos, disparo dos lembretes e o reagendamento após reiniciar.
- Criação, sobrescrita e exclusão de arquivos em `Documentos/Emi` (MediaStore) e geração de PDF.
- Desempenho, consumo de bateria e de memória.
- **Aparência no aparelho**: as telas foram conferidas só nas capturas do Robolectric (escuro e claro). A troca de tema com o app aberto, a barra de status no tema claro, o ícone adaptativo no lançador e a animação do glifo enquanto o modelo pensa não foram vistos num celular.

**Sugestão de roteiro de teste no aparelho:** Sistema › Modelos › baixar os três recomendados › "Testar modelo"; no chat, perguntar "qual o valor do último Pix nos meus prints?" e tocar em "Ligar Prints"; tirar um print do Instagram e pedir "me mostra o último print do Instagram"; Caixa › WhatsApp › Liberar acesso, fechar o WhatsApp, receber uma mensagem e perguntar "qual foi a última mensagem que me mandaram?"; Sistema › Indexação › ligar Pastas e deixar carregando; Busca; perguntar no chat sobre um print; ligar WEB e pesquisar algo; configurar o Gmail e resumir um email; importar uma conversa do WhatsApp e pedir sugestões; pedir um lembrete para daqui a 2 minutos; conferir o Registro de saída.

## O que falta e limitações conhecidas

- **Validação no aparelho** de tudo da seção anterior. Se algo falhar, o app mostra o erro na tela (Sistema › Processador mostra cada tentativa de NPU/GPU/CPU; Indexação lista as falhas por arquivo).
- **Whisper só na CPU.** Não há aceleração por GPU/NPU para o whisper.cpp neste projeto; arquivos longos podem demorar (por isso só roda carregando). Áudios acima de 3 horas são cortados.
- **PDFs escaneados:** OCR em até 40 páginas por arquivo.
- **Fotos sem texto** só são encontradas por conteúdo visual com o EmbeddingGemma 2 baixado. Não há legendas automáticas.
- **Gmail:** só a Caixa de entrada; anexos aparecem pelo nome, mas não são baixados; emails em HTML viram texto.
- **WhatsApp:** só mensagens recebidas por notificação (a partir do momento em que o acesso é liberado, com o WhatsApp fechado e a conversa não silenciada) e conversas exportadas. Mensagens antigas só pela importação. Notificações de outros apps (Instagram, bancos) não são lidas. Sem número de telefone, o Emi abre a conversa (vinda de uma notificação) com o texto copiado para colar, ou a folha de compartilhar.
- **Agenda e alarmes** abrem os apps do sistema preenchidos; quem salva é você (o Emi não escreve direto na agenda).
- **Arquivos do Emi:** só os criados por ele podem ser editados ou apagados. Se o app for reinstalado, o Android deixa de considerá-los do Emi e eles param de aparecer na lista (continuam na pasta).
- **Contexto do chat:** a conversa com o modelo é reiniciada antes do limite (cerca de 5,2 mil tokens na GPU/CPU e 2,6 mil no NPU) ou depois de 30 minutos, mantendo as últimas mensagens (6 na GPU/CPU, 3 no NPU) sem as fontes antigas.
- **Prints por app:** o Pixel não grava o nome do app no arquivo do print, então "print do Instagram" é reconhecido pelo texto típico da tela (curtidas, seguir, stories…) e, com o EmbeddingGemma 2, pela semelhança visual. Prints sem texto característico podem não aparecer.
- **Região da pesquisa** fixa em Brasil (pt-BR); interface só em português.
- **APK de 71 MB:** sem minificação (R8 desligado) para evitar quebrar as bibliotecas nativas e o JavaMail. Pode ser reduzido depois de testar no aparelho.
