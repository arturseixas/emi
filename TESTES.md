# Emi 0.1.0: o que foi testado, o que não foi e o que falta

Ambiente de desenvolvimento: contêiner Linux x86_64 na nuvem, **sem virtualização (sem /dev/kvm)**. Por isso não houve emulador Android nem aparelho físico: tudo que depende do celular rodando o app de verdade está na seção "Não testado". Por sua instrução, os modelos **não foram baixados** aqui; foram consultados só os metadados (tamanho, SHA-256 e licença) na API do Hugging Face.

## Testado (automatizado, todos passando)

**80 testes**, rodados com `./gradlew :core:test :websearch:test :app:testDebugUnitTest`.

### Módulo `websearch` (20 testes, JVM)
- Parser com páginas de exemplo das versões **HTML e Lite** do DuckDuckGo: resultados orgânicos, anúncios e patrocinados ignorados, as duas versões trazem os mesmos links, link de redirecionamento `uddg=` resolvido, esquemas perigosos (`javascript:` etc.) rejeitados, página sem estrutura conhecida não vira resultado.
- Bloqueio: desafio "anomaly" (CAPTCHA) do HTML e do Lite, HTTP 403/429 e desafio Cloudflare viram "bloqueado"; com CAPTCHA o cliente **não tenta o Lite nem repete**.
- Cliente: busca por POST no HTML e grava no cache; falha de rede no HTML tenta o Lite; teto por janela recusa sem fazer requisição.
- Limitador (intervalo mínimo e teto por janela), cache com validade e chave normalizada, leitor de páginas com cache, e o registro de saída de rede gravado a cada requisição.

### Módulo `core` (38 testes, JVM)
- **Índice e busca** (7): SQLite real com a extensão **sqlite-vec compilada para o host**; busca híbrida (FTS5 + vetores de texto e de imagem) com e sem a extensão; item alterado volta para a fila; o que foi apagado do aparelho sai do índice; mudança de dimensão do embedding recria as tabelas; troca de modelo zera vetores e mantém a busca por palavras.
- **Agente e segurança** (10): remoção de tokens de controle e delimitadores forjados, embrulho de conteúdo externo com aviso de injeção, prompt do sistema, numeração de fontes, especificações das 18 ferramentas, política (enviar/apagar/sobrescrever exigem confirmação; WhatsApp/agenda exigem toque; web só com WEB ligado), leitura de argumentos e de chamada de ferramenta escrita no texto, rastreio de destinatário vindo só de conteúdo externo.
- **Gmail** (4) contra um servidor IMAP/SMTP local (GreenMail): listar, buscar e ler **sem marcar como lido** (com um teste de controle que prova que o teste detectaria a marcação), envio com autenticação e cabeçalho de resposta, senha errada falha e nunca aparece em `toString`.
- **WhatsApp** (7): exportações Android pt-BR (multilinha, mensagens de sistema), iOS (colchetes, segundos, caracteres invisíveis), formato americano 12 h, nome da conversa pelo arquivo, notificações em grupo com MessagingStyle, resumo e outros apps ignorados, deduplicação.
- **Formatos** (10): DOCX escrito e lido de volta (títulos, listas, tabela, acentos), DOCX inválido, Markdown, CSV (aspas, vírgulas, quebras, ponto e vírgula), divisão em trechos, reamostragem de áudio 48 kHz→16 kHz (frequência preservada, sem aliasing), WAV, datas e dias da semana, prefixos do EmbeddingGemma 2 conforme o model card.

### Módulo `app` (22 testes, Robolectric com SQLite real)
- **Ferramentas do assistente** (9): criar nota indexa e a busca local acha com fonte e conteúdo embrulhado como dado; WhatsApp, evento, alarme e lembrete viram cartões e **nada abre nem é agendado sem toque**; lembrete no passado e data inválida recusados; web desligada recusa sem tocar na rede (registro de saída vazio); editar/apagar só arquivos do Emi; email sem conta não cria rascunho nem conecta; abrir app depois de ler conteúdo externo exige toque; ferramenta desconhecida; limpeza das sugestões do modelo.
- **Importação do WhatsApp** (2): .zip exportado detectado pelo conteúdo, reimportação sem duplicar, conversa entra na busca; .txt importado; arquivo que não é conversa é recusado com mensagem clara.
- **Telas** (11, capturas em `docs/screenshots`): chat vazio, chat com fontes e cartão de email, **diálogo de confirmação de envio**, busca com resultados e aviso de "só palavras", notas, email sem conta, lista do WhatsApp, conversa do WhatsApp, lembretes, modelos, indexação, configuração do email e registro de saída.

### Build e empacotamento
- `assembleDebug` e `assembleRelease` sem erros; Android Lint sem erros (`abortOnError = true`).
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
- **Leitor de notificações do WhatsApp** e abertura do WhatsApp com a mensagem.
- Abrir a agenda e o Relógio preenchidos, disparo dos lembretes e o reagendamento após reiniciar.
- Criação, sobrescrita e exclusão de arquivos em `Documentos/Emi` (MediaStore) e geração de PDF.
- Desempenho, consumo de bateria e de memória.

**Sugestão de roteiro de teste no aparelho:** Sistema › Modelos › baixar os três recomendados › "Testar modelo"; Sistema › Indexação › ligar Prints e Pastas e deixar carregando; Busca; perguntar no chat sobre um print; ligar WEB e pesquisar algo; configurar o Gmail e resumir um email; importar uma conversa do WhatsApp e pedir sugestões; pedir um lembrete para daqui a 2 minutos; conferir o Registro de saída.

## O que falta e limitações conhecidas

- **Validação no aparelho** de tudo da seção anterior. Se algo falhar, o app mostra o erro na tela (Sistema › Processador mostra cada tentativa de NPU/GPU/CPU; Indexação lista as falhas por arquivo).
- **Whisper só na CPU.** Não há aceleração por GPU/NPU para o whisper.cpp neste projeto; arquivos longos podem demorar (por isso só roda carregando). Áudios acima de 3 horas são cortados.
- **PDFs escaneados:** OCR em até 40 páginas por arquivo.
- **Fotos sem texto** só são encontradas por conteúdo visual com o EmbeddingGemma 2 baixado. Não há legendas automáticas.
- **Gmail:** só a Caixa de entrada; anexos aparecem pelo nome, mas não são baixados; emails em HTML viram texto.
- **WhatsApp:** só mensagens recebidas por notificação (a partir do momento em que a captura é ligada) e conversas exportadas. Sem número de telefone, o Emi abre a conversa (vinda de uma notificação) com o texto copiado para colar, ou a folha de compartilhar.
- **Agenda e alarmes** abrem os apps do sistema preenchidos; quem salva é você (o Emi não escreve direto na agenda).
- **Arquivos do Emi:** só os criados por ele podem ser editados ou apagados. Se o app for reinstalado, o Android deixa de considerá-los do Emi e eles param de aparecer na lista (continuam na pasta).
- **Contexto do chat:** a conversa com o modelo é reiniciada perto de 9 mil tokens, mantendo as 6 últimas mensagens.
- **Região da pesquisa** fixa em Brasil (pt-BR); interface só em português.
- **APK de 71 MB:** sem minificação (R8 desligado) para evitar quebrar as bibliotecas nativas e o JavaMail. Pode ser reduzido depois de testar no aparelho.
