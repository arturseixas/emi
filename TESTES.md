# Emi 0.4.1: o que foi testado, o que não foi e o que falta

Ambiente de desenvolvimento: contêiner Linux x86_64 na nuvem, **sem virtualização (sem /dev/kvm)**. Por isso não houve emulador Android nem aparelho físico: tudo que depende do celular rodando o app de verdade está na seção "Não testado". Por sua instrução, os modelos **não foram baixados** aqui; foram consultados só os metadados (tamanho, SHA-256 e licença) na API do Hugging Face. Para a voz neural, a implementação foi conferida com grafos ONNX pequenos gerados nos testes, com os mesmos nomes de entradas e saídas do Supertonic 3, e não com os pesos reais.

## O que mudou na 0.4.1 (memória)

Pedido: o assistente esquece o que o usuário diz na mensagem seguinte.

Causa: o contexto do modelo é limitado (8192 tokens na GPU/CPU e 4096 no NPU) e a conversa recomeça quando passa de ~5,2 mil (~2,6 mil no NPU, onde o prompt de instruções já ocupa cerca de metade). Na volta, só as últimas 3 a 6 mensagens, cortadas, eram reenviadas. Com fontes numeradas no turno, isso acontecia em poucas mensagens.

| Parte | Como foi feita | O que depende do aparelho |
|---|---|---|
| Memória de longo prazo | Tabela `memories` (esquema v3, migração automática), `MemoryRepo`, texto em `core/memory/Memory.kt`. Comandos diretos sem modelo ("lembra que…", "guarda isso:", "não esquece que…", "meu nome é…", "esquece…"); ferramenta `remember` para o modelo; bloco "Memória" no prompt (até 500 caracteres no NPU, 2000 nos outros, os itens mais novos primeiro) | Se o Gemma 4 chama `remember` sozinho quando você conta algo (não foi avaliado; os comandos diretos não dependem disso) |
| Memória da conversa | O que o usuário disse fora da janela do histórico volta no prompt ("Antes, nesta conversa, o usuário disse…"); histórico de 4 (NPU) ou 8 mensagens, as do usuário inteiras. A conversa do modelo só recomeça quando a memória muda por fora (tela ou cartão), não depois de um `remember` feito nela | Quanto contexto sobra no Tensor G5 |
| Segurança | Recusa senhas, códigos, CPF e cartões; remove delimitadores de dados externos; `remember` depois de conteúdo externo vira cartão com toque; esquecer sempre pede confirmação; tela com chave para desligar | |

Custo: +~400 caracteres no prompt de instruções (a tolerância do teste de tamanho subiu de 6.200 para 6.600 e de 7.400 para 7.800).

## O que mudou na 0.4.0

Pedido: voz mais realista, busca em prints melhor e parar de prometer funções que não existem (exemplo: tocar uma música específica no Spotify).

| Parte | Como foi feita | O que ainda depende do aparelho |
|---|---|---|
| Voz natural | **Supertonic 3** (Supertone, OpenRAIL-M, 16 arquivos do commit `3cadd1ee`) com ONNX Runtime 1.32.0 na CPU. Pré-processamento e inferência em Kotlin (`core/voice/Supertonic.kt`) transcritos da referência oficial em Python; os testes comparam a saída com essa referência, amostra a amostra, com os mesmos ruídos. Normalização pt-BR de números, valores, datas e horas (`core/text/SpokenPt.kt`). Geração numa thread e reprodução por `AudioTrack` ao mesmo tempo, com passos de 8 caindo para 5 se ficar lento. Falha ao carregar passa a fala para a voz do Android | Qualidade da voz em português, tempo da primeira fala, uso de memória (estimado em 400–500 MB enquanto fala) e velocidade no Tensor G5 |
| Download em várias partes | Um modelo pode ter vários arquivos: cada um retoma com `Range`, é conferido sozinho (SHA-256 ou hash Git do commit) e um arquivo corrompido é apagado e baixado de novo sem perder os outros. Uma linha só no Registro de saída | Download real dos 401 MB |
| Busca em prints | Números do texto também indexados como dígitos ("R$ 1.250,00" acha "1250"); números do pedido viram termo exato (80 não acha 800); grupos de sinônimos (luz/Enel/energia…); tabela FTS5 `trigram` para palavras grudadas pelo OCR; aviso ao modelo quando nenhum resultado tem todos os termos; migração do índice antigo na abertura | Qualidade com prints reais |
| OCR | Prints na resolução cheia; prints de rolagem lidos em faixas de 2400 px com 160 px de sobreposição (`core/index/ImageTiles.kt`), juntando o texto sem repetir a emenda | Tempo do ML Kit por faixa no Tensor G5 |
| Prints novos | Gatilho de mudança na galeria do WorkManager (`addContentUriTrigger`), bateria fora do nível baixo, até 6 prints por vez; a busca usa o contador de mudanças do MediaStore para varrer só quando a galeria mudou | Se o Android entrega o gatilho com o app em segundo plano há muito tempo (buckets de standby) |
| Sem promessas falsas | Regra no prompt ("sem ferramenta nada acontece"), descrição das ferramentas dizendo o que existe, verificação do texto final que pega "fiz"/"já liguei" sem a ferramenta ter rodado. Nova ação: tocar música pelo nome (`MEDIA_PLAY_FROM_SEARCH` no app pedido) | Se o Spotify toca direto ou só abre a busca (depende da versão do app) |


## O que mudou na 0.3.0 (voz e acesso rápido)

Pedido: o app deve parecer integrado ao aparelho, fazer coisas no celular, ter modo de voz e abrir rápido de qualquer lugar.

| Parte | Como foi feita | Limite do Android que ficou |
|---|---|---|
| Comandos do celular | Leitor de frases em português (`core/device/DeviceCommands.kt`, sem modelo) que reconhece lanterna, timer, alarme, música, volume, modo de toque, painéis do sistema, câmera, abrir app, hora, data e bateria. Execução com APIs públicas (`app/device/DeviceControl.kt`). O modelo usa os mesmos comandos pela ferramenta `device` | Apps não ligam Wi-Fi, Bluetooth, dados, NFC, localização nem mudam o brilho sozinhos: o Emi abre o painel e explica. Silencioso/vibrar exigem acesso ao Não perturbe (cartão Permitir). Timer e alarme dependem de o app de relógio aceitar `EXTRA_SKIP_UI` |
| Modo de voz | Reconhecedor offline do Android (pt-BR) e, na falta dele, Whisper com detecção de fim de fala. Respostas faladas frase a frase enquanto o modelo escreve (`core/text/Speech.kt` tira Markdown, lê tabelas por linha, troca código por "O código está na tela"). Conversa contínua até silêncio | Apps de terceiros não têm palavra de ativação ("Ok, Emi"): a voz começa por um toque, pelo botão liga/desliga ou pelo bloco |
| Por cima de qualquer app | Activity translúcida (`QuickActivity`) para `ACTION_ASSIST`, `VOICE_COMMAND`, bloco, widgets, atalhos e bolha (`BubbleActivity`) | O papel de assistente digital não pode ser pedido pelo app: o usuário escolhe nas Configurações (o Emi abre a tela) |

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

**170 testes**, rodados com `./gradlew :core:test :websearch:test :app:testDebugUnitTest`.

### Módulo `websearch` (20 testes, JVM)
- Parser com páginas de exemplo das versões **HTML e Lite** do DuckDuckGo: resultados orgânicos, anúncios e patrocinados ignorados, as duas versões trazem os mesmos links, link de redirecionamento `uddg=` resolvido, esquemas perigosos (`javascript:` etc.) rejeitados, página sem estrutura conhecida não vira resultado.
- Bloqueio: desafio "anomaly" (CAPTCHA) do HTML e do Lite, HTTP 403/429 e desafio Cloudflare viram "bloqueado"; com CAPTCHA o cliente **não tenta o Lite nem repete**.
- Cliente: busca por POST no HTML e grava no cache; falha de rede no HTML tenta o Lite; teto por janela recusa sem fazer requisição.
- Limitador (intervalo mínimo e teto por janela), cache com validade e chave normalizada, leitor de páginas com cache, e o registro de saída de rede gravado a cada requisição.

### Módulo `core` (84 testes, JVM)
- **Memória** (4): pedidos de lembrar e esquecer ("lembra que…", "guarda isso:", "não esquece que…", "meu nome é…", "esquece o que eu disse sobre…") e o que **não** conta ("me lembra amanhã…", "lembra de comprar pão", "esquece" sozinho); senhas, token, CPF, cartão e CVV recusados, delimitadores de dados externos removidos, limite de 220 caracteres; tabela que não repete, acha o que esquecer e para em 60 itens; bloco do prompt dentro do limite com os itens mais novos, ferramenta `remember` só com a memória ligada. "Vou guardar isso" e "Guardei!" sem a ferramenta são pegos pela checagem de promessas.
- **Voz natural** (5): configuração, vozes e índice de caracteres do Supertonic 3 lidos dos arquivos; pré-processamento do texto (acentos decompostos, símbolos, pontuação final, marca de idioma `<pt>`); divisão em pedaços de até 300 caracteres; inferência completa (duração, codificador, 8 passos do estimador e vocoder) com grafos ONNX de teste no ONNX Runtime real, **igual à referência em Python** (diferença máxima abaixo de 1e-4 por amostra); emojis saem no pré-processamento e letras fora do índice são puladas.
- **Números falados** (3): valores ("R$ 1.250,50", milhões "de reais"), porcentagem, temperatura, horas (meio-dia, meia-noite e meia), datas, ordinais e "nº", unidades no singular e plural, telefone lido dígito a dígito, feminino ("duas pessoas", "uma hora"), decimais com "vírgula".
- **Promessas sem ferramenta** (4): "Claro! Vou tocar Yellow do Coldplay no Spotify", "Estou procurando a música, só um momento", "Pronto, coloquei a playlist", "Feito! Liguei o Wi-Fi." e outras são marcadas quando nenhuma ferramenta rodou; recusas honestas ("Não consigo tocar músicas no Spotify por aqui…"), informação com fonte e citação de conteúdo externo não são; com a ferramenta rodando, nada é marcado.
- **Busca em prints** (5): números do texto e do pedido (milhar pt e en, telefone com e sem DDD, CPF, "2 mil", datas e horas ignoradas); sinônimos e junção de faixas do OCR sem repetir a emenda; planejamento das faixas (print normal inteiro, foto de 50 MP reduzida, print de rolagem coberto com sobreposição exata, limite de 20 faixas); busca real em SQLite: "1250" e "R$ 1.250" acham "R$ 1.250,00", "80" não acha "800", "conta de luz" acha a fatura da Enel, "pedido entregue" acha "Seupedidofoientregue", telefone sem DDD, valor inexistente volta marcado como "só parecido"; banco no formato antigo ganha trigramas e números ao abrir.
- **Leitor de pedidos e roteador** (6), com as frases exatas das capturas enviadas: "Qual o valor do último Pix que aparece nos meus prints?", "Qual foi a última mensagem que me mandaram?", "Vamos dizer aqui do contato da minha mãe"; fonte, recência, períodos ("ontem", "semana passada", "em março"), radicais ("enviei"→"envi"), app do print, "print do WhatsApp" tratado como print, "nota fiscal" não vira nota; associação de parentesco a conversas (mãe/mamãe/mainha…) e recusa quando há empate.
- **Markdown** (5): títulos, listas aninhadas e numeradas, citações, código (inclusive bloco não fechado), tabelas, links, negrito/itálico/tachado; citações sem fonte removidas com o espaço anterior; `**` não fechado fica literal.
- **Tamanho do prompt** (1): limite para caber no contexto de 4096 tokens do NPU com folga.
- **Índice e busca** (8): busca estruturada (Pix mais recente nos prints, Instagram por palavras típicas, radical "enviei", listagem por período, período vazio e relaxamento quando a busca estrita não acha nada); SQLite real com a extensão **sqlite-vec compilada para o host**; busca híbrida (FTS5 + vetores de texto e de imagem) com e sem a extensão; item alterado volta para a fila; o que foi apagado do aparelho sai do índice; mudança de dimensão do embedding recria as tabelas; troca de modelo zera vetores e mantém a busca por palavras.
- **Agente e segurança** (10): remoção de tokens de controle e delimitadores forjados, embrulho de conteúdo externo com aviso de injeção, prompt do sistema, numeração de fontes, especificações das 19 ferramentas, política (enviar/apagar/sobrescrever exigem confirmação; WhatsApp/agenda exigem toque; web só com WEB ligado), leitura de argumentos e de chamada de ferramenta escrita no texto, rastreio de destinatário vindo só de conteúdo externo.
- **Gmail** (4) contra um servidor IMAP/SMTP local (GreenMail): listar, buscar e ler **sem marcar como lido** (com um teste de controle que prova que o teste detectaria a marcação), envio com autenticação e cabeçalho de resposta, senha errada falha e nunca aparece em `toString`.
- **WhatsApp** (7): exportações Android pt-BR (multilinha, mensagens de sistema), iOS (colchetes, segundos, caracteres invisíveis), formato americano 12 h, nome da conversa pelo arquivo, notificações em grupo com MessagingStyle, resumo e outros apps ignorados, deduplicação.
- **Comandos do celular** (6): dezenas de frases reais em português, com e sem acento e com prefixos ("ei Emi", "por favor", "pode"): lanterna ligar/desligar/alternar; timer com números por extenso ("uma hora e meia", "vinte e cinco minutos", "2 minutos e 30 segundos", "me avisa em 15 minutos") e "timer para 10 minutos" (o "para" não é confundido com parar); alarme com "7 e meia", "2 da tarde", "meio-dia", "meia-noite"; música, volume com porcentagem, silencioso/vibrar/normal; painéis; câmera, foto e vídeo; abrir app; hora, data e bateria. Frases que **não** são comando ("como ligar a lanterna no iPhone?", "meu wifi está muito lento hoje", "abre meus prints de ontem", alarme com dia da semana, cancelar timer) não são capturadas e seguem para o modelo.
- **Fala** (6): Markdown para fala (títulos, listas, negrito, links, citações, emojis), tabela lida linha a linha com cabeçalhos e limite de linhas, código substituído, chamada de ferramenta em JSON não é lida; divisão em frases durante o streaming (abreviações como "Sr." e "ex." não cortam, bloco de código inteiro vira uma unidade, listas e tabelas cortam por linha); detecção de fim de fala (fala seguida de silêncio, silêncio sem fala, limite máximo).
- **Formatos** (10): DOCX escrito e lido de volta (títulos, listas, tabela, acentos), DOCX inválido, Markdown, CSV (aspas, vírgulas, quebras, ponto e vírgula), divisão em trechos, reamostragem de áudio 48 kHz→16 kHz (frequência preservada, sem aliasing), WAV, datas e dias da semana, prefixos do EmbeddingGemma 2 conforme o model card.

### Módulo `app` (66 testes, Robolectric com SQLite real)
- **Memória** (4): "lembra que minha filha se chama Ana" guarda na hora (sem modelo), repetir diz que já sabia, senha é recusada, "me lembra…" não vira memória; "esquece o que eu disse da filha" mostra cartão com confirmação e só apaga depois do toque (e "esquece" sem nada parecido segue para o modelo); `remember` do modelo guarda, não duplica, recusa senha e, depois de ler email, vira cartão sem guardar; com a memória desligada nada é guardado.
- **Telas** (23): Sistema › Memória.
- **Modelos e voz** (4): download de um modelo em 3 partes contra um servidor HTTP local (cada parte conferida, marcador gravado, uma linha no registro de saída); retomada com `Range` de uma parte interrompida; parte pequena corrompida falha com o nome do arquivo e a parte grande já baixada é mantida; voz neural baixada vira a voz das respostas ("Supertonic 3 · Feminina 1") e, com arquivos que não carregam, a frase passa para a voz do Android sem se perder, o erro fica guardado e a frase seguinte já vai direto para a voz do Android.
- **Prints** (3): print normal (1280×2856) vai inteiro e na resolução cheia para o OCR; print de rolagem (1280×7000) é decodificado em 3 faixas de 1280 px de largura que cobrem tudo e o texto repetido na emenda sai uma vez; o gatilho de prints novos fica armado com a galeria como gatilho e bateria fora do nível baixo, não duplica, se rearma depois de rodar e é cancelado ao desligar.
- **Fluxo do assistente** (4), sem modelo: a pergunta do Pix roteia para a busca local, acha o comprovante mais recente, avisa o que falta ler e a falta de permissão, e oferece o cartão "Ligar Prints" que refaz a pergunta; "print do Instagram" acha o print certo; WhatsApp sem acesso mostra o diagnóstico e o cartão "Liberar acesso"; "última mensagem" traz a conversa mais recente primeiro; "contato da minha mãe" acha "Mãe ❤️"; "meu pai" sem conversa lista as conversas guardadas; notificação real com MessagingStyle passa pelo serviço de notificações, é guardada, não duplica e entra na busca.
- **Ferramentas do assistente** (10): busca por um valor que não existe avisa o modelo que nenhum item tem aquele número; criar nota indexa e a busca local acha com fonte e conteúdo embrulhado como dado; WhatsApp, evento, alarme e lembrete viram cartões e **nada abre nem é agendado sem toque**; lembrete no passado e data inválida recusados; web desligada recusa sem tocar na rede (registro de saída vazio); editar/apagar só arquivos do Emi; email sem conta não cria rascunho nem conecta; abrir app depois de ler conteúdo externo exige toque; ferramenta desconhecida; limpeza das sugestões do modelo.
- **Celular, voz e acesso rápido** (16), sem modelo: "toca Yellow do Coldplay no Spotify" pede ao Spotify (`MEDIA_PLAY_FROM_SEARCH` com o pacote e a busca) e, sem o Spotify instalado, o Emi diz isso; "ei Emi, timer de 5 minutos" responde na hora e chama o Relógio com 300 s e sem abrir a tela dele; lanterna liga e desliga de verdade (câmera com flash simulada) e, sem flash, o Emi diz que não há lanterna; volume em 40% muda o volume da mídia; "pausa a música" sem nada tocando não manda tecla, e com música manda a tecla de pausa; bateria em 76%, carregando, com tempo para encher; "liga o wifi" abre o painel de Wi-Fi e explica o limite do Android; "abre o xyzzy" (app que não existe) segue para o chat normal; "abre o spotify" abre o app e fecha a folha; vibrar muda o modo de toque; ajuste que falta vira cartão "Permitir" com a tela certa; ferramenta `device` roda direto numa conversa limpa e **vira cartão sem mexer em nada** depois de ler conteúdo externo; **ciclo de voz completo** com microfone simulado: ouve, mostra o parcial, executa "liga a lanterna", fala "Lanterna ligada." com uma voz offline (a voz que exige rede é ignorada e a síntese pela rede vai desligada), volta a ouvir e encerra no silêncio sem erro; erro do microfone aparece com a correção e cancelar para tudo sem enviar nada; `ACTION_ASSIST`, `VOICE_COMMAND` e as ações do Emi abrem a folha, e a bolha não é exportada; bolha não é postada sem permissão de notificações e, com ela, sai como conversa com atalho `emi_bubble`, metadados de bolha, notificação escondida e canal que permite balões.
- **Importação do WhatsApp** (2): .zip exportado detectado pelo conteúdo, reimportação sem duplicar, conversa entra na busca; .txt importado; arquivo que não é conversa é recusado com mensagem clara.
- **Telas** (22, capturas em `docs/screenshots`): Sistema › Voz e atalhos com a voz natural (10 vozes e ritmo), Sistema › Modelos com o Supertonic 3; folha por cima de outro app (vazia, com o resultado de "Timer de 10 minutos" e no tema claro), faixa do modo de voz ouvindo, Sistema › Voz e atalhos, chat vazio com o microfone e os comandos que funcionam sem modelo, chat com Markdown e citação válida (sem `**` nem citação inválida na tela), cartão "Ligar Prints", chat vazio, chat com fontes e cartão de email, **diálogo de confirmação de envio**, busca com resultados e aviso de "só palavras", notas, email sem conta, lista do WhatsApp, conversa do WhatsApp, lembretes, modelos, indexação, configuração do email e registro de saída; e, no **tema claro**, o chat com fontes e a Caixa › WhatsApp.

### Build e empacotamento
- `assembleDebug` e `assembleRelease` sem erros; Android Lint sem erros (`abortOnError = true`). Os 3 avisos `TrustAllX509TrustManager` vêm de uma classe da biblioteca BouncyCastle (`bcpkix`, dependência do PdfBox) que o Emi não usa; as conexões do Emi (Gmail, DuckDuckGo, Hugging Face) usam a validação TLS padrão do Android.
- APK 0.4.1 (86 MB; eram 72 MB, a diferença é o ONNX Runtime) assinado com a mesma chave das versões anteriores (instala por cima).
- APK de release assinado (esquema v2) e verificado com `apksigner verify`; `zipalign -c -P 16` aprovado.
- Todas as 14 bibliotecas nativas arm64 com segmentos alinhados a 16 KB, inclusive `libonnxruntime.so` (verificado com `llvm-readelf`).
- Manifesto conferido com `aapt2`: minSdk 33, targetSdk 36, só arm64, permissões esperadas. No APK de release estão a folha com `ASSIST` e `VOICE_COMMAND`, o bloco (`QS_TILE`), os dois widgets, os atalhos e as permissões novas (`RECORD_AUDIO`, `ACCESS_NOTIFICATION_POLICY`).
- URLs, tamanhos e hashes dos 8 modelos conferidos nos commits fixados do Hugging Face (os 16 arquivos do Supertonic 3 um a um).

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
- **Voz e acesso rápido no aparelho** (tudo da 0.3.0 depende do Android real):
  - Emi aparecendo na lista de *App assistente digital* e abrindo pelo **botão liga/desliga** e pelo **gesto do canto** no Pixel 10 Pro.
  - **Reconhecedor offline do Android em pt-BR** (`createOnDeviceSpeechRecognizer`): disponibilidade, pedido de download do pacote e qualidade. A reserva com Whisper também não rodou com áudio real.
  - **Voz em português** do TextToSpeech do Google no aparelho (nome, qualidade, se está instalada offline).
  - **Bloco** nas Configurações rápidas (diálogo de adicionar e abrir com a tela bloqueada), **widgets** (pedido de fixar no Pixel Launcher e aparência real) e **atalhos** do ícone.
  - **Bolha**: aparência, abrir e recolher, e se o Pixel mostra a bolha de um app que não é de mensagens.
  - **Relógio do Google** aceitando timer e alarme sem abrir a tela (`EXTRA_SKIP_UI`), lanterna com a câmera em uso por outro app, teclas de mídia com Spotify/YouTube Music, e o comportamento do foco de áudio enquanto o Emi fala.
- Desempenho, consumo de bateria e de memória.
- **Aparência no aparelho**: as telas foram conferidas só nas capturas do Robolectric (escuro e claro). A troca de tema com o app aberto, a barra de status no tema claro, o ícone adaptativo no lançador e a animação do glifo enquanto o modelo pensa não foram vistos num celular.

- **Memória no aparelho com o modelo real**: se o Gemma 4 chama `remember` por conta própria e usa a memória e o resumo da conversa nas respostas.
- **Voz natural no aparelho** (tudo da voz neural): download dos 16 arquivos, carregar o ONNX Runtime no Tensor G5, qualidade da pronúncia em português (o Supertonic 3 tem pt entre as 31 línguas, mas a pronúncia de nomes e siglas não foi ouvida), tempo da primeira fala e memória.
- **Gatilho de prints novos** e o OCR em faixas com o ML Kit de verdade.
- **Tocar música pelo nome** com o Spotify e o YouTube Music reais.

**Roteiro da 0.4.1 no aparelho:** no chat, dizer "lembra que minha filha se chama Ana" e conferir em Sistema › Memória; abrir um chat novo e perguntar "como minha filha se chama?"; dizer algo sem pedir para guardar ("meu cachorro é o Thor"), fazer 4 ou 5 perguntas com fontes e voltar a perguntar o nome do cachorro; "esquece o que eu disse da filha" e tocar em Esquecer.

**Roteiro da 0.4.0 no aparelho:** Sistema › Modelos › baixar Supertonic 3; Sistema › Voz e atalhos › ligar Voz natural, tocar em algumas vozes e em Testar voz; no modo de voz perguntar "quanto foi o pix de 1.250?" e ouvir a resposta; tirar um print de um comprovante e, em seguida, perguntar por ele pelo valor; tirar um print de rolagem longo e procurar uma palavra do fim; perguntar "print da conta de luz"; pedir "toca Yellow do Coldplay no Spotify".

**Roteiro da 0.3.0 no aparelho:** sem modelo, tocar em "Liga a lanterna" e em "Timer de 10 minutos" no chat; tocar no microfone e dizer "quanto de bateria eu tenho"; Sistema › Voz e atalhos › Definir como assistente, escolher Emi e configurar o botão liga/desliga; abrir outro app, segurar o botão e dizer "pausa a música"; adicionar o bloco e o widget redondo; ligar a bolha; com o modelo baixado, perguntar algo por voz e conferir se a resposta é curta e falada.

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
- **Voz:** sem palavra de ativação (o Android só oferece isso ao assistente do sistema por um serviço privilegiado); a escuta começa por toque, botão liga/desliga, bloco ou widget. Os comandos do celular entendem frases curtas e diretas; pedidos compostos ("liga a lanterna e põe um timer") vão para o modelo, que pode usar a ferramenta `device` uma vez por pedido.
- **Comandos que o Android não permite:** Wi-Fi, Bluetooth, dados, NFC, localização e brilho abrem o painel do sistema em vez de mudar sozinhos. Alarme com dia da semana e cancelar timer não são comandos diretos (vão ao modelo, que abre o Relógio preenchido).
- **Região da pesquisa** fixa em Brasil (pt-BR); interface só em português.
- **Memória:** o modelo só usa o que cabe no prompt (500 caracteres no NPU, 2000 nos outros): com muitos itens, os mais antigos ficam fora do prompt (continuam guardados). Pedidos de guardar fora dos formatos reconhecidos dependem de o modelo chamar `remember`. O prompt de instruções cresceu um pouco, o que tira contexto no NPU.
- **Voz natural:** ~401 MB baixados no app; enquanto fala usa cerca de 400–500 MB de RAM (estimativa pelos tamanhos dos grafos, não medida no aparelho) e sai da memória 3 minutos depois da última fala. A primeira fala depois de abrir o app espera o modelo carregar. Nomes estrangeiros e siglas podem sair com pronúncia estranha.
- **Tocar música pelo nome** depende de o app de música aceitar o pedido padrão do Android (`MEDIA_PLAY_FROM_SEARCH`): alguns começam a tocar, outros só abrem a busca. Playlists e álbuns específicos seguem a mesma regra.
- **Busca em prints:** os sinônimos são uma lista fixa (contas, comprovantes, viagens…); outras palavras dependem do texto exato ou, com o EmbeddingGemma 2, da busca por significado. Prints de rolagem acima de 20 telas são lidos só no começo.
- **APK de 86 MB:** sem minificação (R8 desligado) para evitar quebrar as bibliotecas nativas e o JavaMail. Pode ser reduzido depois de testar no aparelho.
