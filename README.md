# Emi

Assistente pessoal com IA local para Android. O Emi indexa fotos, prints, PDFs, documentos, áudios, notas e conversas do WhatsApp, responde perguntas citando o arquivo de origem e executa tarefas (arquivos, pesquisa na web, email, WhatsApp, agenda, alarmes e lembretes). Também controla o celular (lanterna, timer, alarme, música, volume, silencioso, câmera, abrir apps), conversa por voz e abre por cima de qualquer app pelo botão liga/desliga, pelo bloco das Configurações rápidas, por widgets ou por uma bolha flutuante. A indexação e os modelos rodam no aparelho, sem PC, VPS, Termux ou serviço em nuvem.

Aparelho alvo: **Pixel 10 Pro** (Tensor G5, 16 GB). Requer Android 13 ou mais novo, processador arm64.

| Memória | Voz natural | Por cima de qualquer app | Modo de voz |
|---|---|---|---|
| ![](docs/screenshots/25_sistema_memoria.png) | ![](docs/screenshots/23_sistema_voz_natural.png) | ![](docs/screenshots/19_rapido_vazio.png) | ![](docs/screenshots/22_voz_ouvindo.png) |
| **Chat com Markdown e fonte** | **Ligar fonte pelo chat** | **Tema claro** | **Caixa › WhatsApp (claro)** |
| ![](docs/screenshots/14_chat_markdown.png) | ![](docs/screenshots/15_chat_ligar_prints.png) | ![](docs/screenshots/16_claro_chat.png) | ![](docs/screenshots/17_claro_whatsapp.png) |
| **Chat vazio** | **Confirmação de envio** | **Busca** | **Sistema › Modelos** |
| ![](docs/screenshots/01_chat_vazio.png) | ![](docs/screenshots/03_chat_confirmar_envio.png) | ![](docs/screenshots/04_busca.png) | ![](docs/screenshots/10_sistema_modelos.png) |

As capturas são das telas reais do app, renderizadas nos testes (Robolectric) com dados de teste. Outras estão em [`docs/screenshots`](docs/screenshots).

O que foi testado, o que não foi e o que falta: **[TESTES.md](TESTES.md)**.

### Novidades da 0.4.1 (memória)

- **O Emi lembra do que você conta.** Antes, o que você dizia podia sumir na pergunta seguinte: o contexto do modelo é pequeno e a conversa recomeça quando enche (mais cedo com fontes grandes ou no modelo para NPU), levando só as últimas mensagens. Agora há dois níveis de memória:
  - **Memória de longo prazo** (Sistema › Memória): frases que você pede para guardar. "Lembra que minha filha se chama Ana", "guarda isso: moro em Recife", "não esquece que sou alérgico a dipirona" e "meu nome é Artur" são guardados na hora, sem passar pelo modelo, e entram no prompt de toda conversa. O modelo também pode guardar sozinho algo durável que você contar (ferramenta `remember`). "Esquece o que eu disse da dieta" mostra um cartão com os itens e só apaga depois do seu toque. Na tela você vê tudo, adiciona, esquece um item ou apaga tudo (com confirmação) e liga ou desliga a memória.
  - **Memória da conversa**: o que você disse antes da janela do histórico volta resumido no prompt quando a conversa do modelo recomeça, e o histórico ficou maior (4 mensagens no NPU, 8 nos outros) com as suas mensagens inteiras.
- **Limites de segurança.** Senhas, códigos de segurança, CPF e números de cartão nunca são guardados (o Emi recusa e explica). Depois de ler email, site ou mensagem no mesmo turno, o modelo não escreve na memória sozinho: aparece um cartão para você tocar, para que um texto malicioso não plante lembranças. O modelo é instruído a não usar a memória em buscas na web nem em emails sem você pedir. Tudo fica só no celular; são no máximo 60 itens de até 220 caracteres.
- "Me lembra amanhã às 9h…" continua sendo lembrete (notificação), não memória.

### Novidades da 0.4.0 (voz natural, busca em prints, sem promessas falsas)

- **Voz natural.** As respostas podem ser faladas pelo **Supertonic 3**, um modelo de voz neural que roda no aparelho (CPU, ONNX Runtime), em vez da voz robótica do Android. São 10 vozes (5 femininas e 5 masculinas) e três ritmos. Baixe em Sistema › Modelos (401 MB, 16 arquivos, cada um conferido por hash) e escolha a voz em Sistema › Voz e atalhos (tocar numa voz já faz ela falar uma frase). Números, valores, datas, horas, porcentagens e unidades são escritos por extenso antes de falar ("R$ 1.250,50" vira "mil duzentos e cinquenta reais e cinquenta centavos", "14:30" vira "catorze e trinta", "00:30" vira "meia-noite e meia"). Sem o modelo baixado, ou se ele falhar ao carregar, o Emi usa a voz do Android e o que faltava falar continua nela.
- **Busca em prints.**
  - **Valores e números do jeito que você pergunta.** "pix de 1250", "pix de R$ 1.250" e "1.250,00" acham o mesmo print. "80" não acha "800". Telefones e códigos acham com ou sem pontos, traços e DDD.
  - **Contas pelo apelido.** "conta de luz" acha a fatura da Enel (ou Cemig, Copel, Light…); "água" acha Sabesp e outras; "comprovante" acha "recibo"; "boleto" acha "linha digitável". Há grupos para Pix, nota fiscal, voo, hotel, endereço, aluguel, salário, rastreio, ingresso, multa, remédio, Wi-Fi, internet, senha e cartão.
  - **Palavras que o OCR grudou** ("Seupedidofoientregue") são achadas por pedaços de texto quando a busca por palavra não acha nada.
  - **OCR sem perder letra.** Prints são lidos na resolução cheia (antes eram reduzidos para 2048 px) e prints de rolagem são lidos em faixas que se sobrepõem, com o texto repetido na emenda removido. Antes, um print longo encolhia até a letra ficar ilegível.
  - **Print novo entra na hora.** Com "Ler prints novos na hora" (ligado por padrão), o Android avisa o Emi quando a galeria muda e o texto dos prints novos é lido em segundos, até 6 por vez. Na busca, o Emi agora percebe pela própria galeria que há imagem nova, em vez de esperar um minuto entre varreduras.
  - **Quando nada bate, ele diz.** Se nenhum print tem todos os termos (por exemplo, nenhum tem "999"), o modelo é avisado de que os resultados são só parecidos e deve dizer isso, em vez de apresentar o print errado como resposta.
  - O índice antigo é atualizado sozinho na primeira abertura (números e pedaços de texto dos itens já lidos).
- **Sem prometer o que não faz.** O modelo não diz mais que vai fazer algo que nenhuma ferramenta faz, e não anuncia "fiz" ou "vou fazer" antes do resultado da ferramenta; se o texto da resposta disser que fez algo que não aconteceu, o app avisa. **Tocar música pelo nome agora existe:** "toca Yellow do Coldplay no Spotify" pede ao app escolhido (Spotify, YouTube Music…) para buscar e tocar. Se o app não estiver instalado, o Emi diz isso.

### Novidades da 0.3.0 (voz e acesso rápido)

- **Comandos do celular, na hora.** "Liga a lanterna", "timer de 10 minutos", "me acorda às 6h30", "pausa a música", "volume em 40%", "coloca no vibrar", "abre o Spotify", "tira uma foto", "quanto de bateria eu tenho?", "que horas são?". Esses pedidos não passam pelo modelo: o Emi reconhece a frase e usa a API do Android direto. Por isso funcionam mesmo **antes de baixar o modelo**. O modelo também pode usar esses comandos no meio de uma conversa (ferramenta `device`).
- **O que o Android não deixa um app fazer, o Emi diz.** Apps não podem ligar ou desligar Wi-Fi, Bluetooth, dados, NFC e localização nem mudar o brilho sozinhos. Nesses casos o Emi abre o painel do sistema (o de Wi-Fi aparece por cima, sem sair do app) e explica o motivo. Silencioso e vibrar precisam do acesso ao Não perturbe; se faltar, aparece um cartão **Permitir** que abre a tela certa.
- **Modo de voz.** Toque no microfone do chat: o Emi ouve, mostra o que entendeu, responde e **fala a resposta**. Depois volta a ouvir, até você ficar em silêncio. Toque na faixa para enviar antes ou para interromper a fala. Com o pedido por voz, o modelo responde em até três frases curtas, sem tabelas nem listas. O reconhecimento é feito **no aparelho**: primeiro o reconhecedor offline do Android em pt-BR e, se ele não estiver disponível, o Whisper do próprio Emi. O reconhecimento online nunca é usado. A fala usa só vozes em português instaladas no aparelho.
- **Por cima de qualquer app.** Uma folha do Emi abre sobre o app em uso, mostra só a conversa daquela chamada e fecha quando você toca fora. Ela abre de seis jeitos:
  - **botão liga/desliga ou canto da tela**, com o Emi como assistente digital do aparelho;
  - **bloco "Emi"** nas Configurações rápidas;
  - **widget em barra** ("Pergunte ao Emi" e o microfone) ou **widget redondo** (já abre ouvindo);
  - **atalhos do ícone** (toque e segure: Falar, Perguntar);
  - **bolha flutuante**, que fica sobre os apps;
  - botão de headset que chama o assistente de voz.
- **Cartões continuam exigindo toque.** Pela voz ou pela folha, enviar, apagar e sobrescrever seguem pedindo confirmação na tela; a voz avisa "Toque no cartão na tela para continuar". Se o modelo leu email, mensagem, site ou arquivo naquela resposta, um comando no celular sugerido por ele vira cartão em vez de rodar sozinho.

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

1. Copie [`dist/Emi-0.4.1.apk`](dist/Emi-0.4.1.apk) (86 MB) para o celular. SHA-256: `6aacdc10e427f586de1ea2d83e6aae9c387f7e2b0975eba50e15b4b381b57f81`. Se uma versão anterior já estiver instalada, instale por cima: mesma chave, os dados e modelos baixados continuam.
2. Abra o arquivo no app Arquivos e permita "instalar apps desconhecidos" para ele quando o Android pedir.
3. O Play Protect pode avisar que o app não é conhecido (ele não está na Play Store). Toque em "Mais detalhes" › "Instalar mesmo assim".

O APK é assinado com a chave de release do projeto (certificado SHA-256 `0f5b6a5436aa20c58180158c14641eeaa01d9159dcee8191240b1c155026eb8d`). Atualizações precisam ser assinadas com a mesma chave (veja a seção 8).

## 2. Primeira configuração

Nada é pedido na instalação. Cada permissão aparece quando você usa a função correspondente.

### 2.1 Modelos (Sistema › Modelos)

Os modelos são baixados **dentro do app**, direto do Hugging Face, de um commit fixo, e conferidos por hash antes de serem usados (SHA-256; nos arquivos pequenos da voz, o hash Git do commit). A voz neural tem 16 arquivos: cada um retoma de onde parou e é conferido sozinho, e um arquivo corrompido é baixado de novo sem perder os outros. O download continua em segundo plano (com notificação), retoma de onde parou e por padrão só usa Wi-Fi.

| Função | Modelo | Tamanho | Onde roda | Precisa? |
|---|---|---|---|---|
| Chat, resumos, sugestões | **Gemma 4 E4B** (recomendado) | 3,66 GB | GPU, com reserva na CPU | Sim (um dos três) |
| | Gemma 4 E2B | 2,59 GB | GPU ou CPU, mais leve | |
| | Gemma 4 E2B · NPU Tensor G5 | 3,21 GB | NPU do Tensor G5 (experimental) | |
| Busca por significado e por imagem | **EmbeddingGemma 2 texto+imagem 440M** (recomendado) | 388 MB | GPU, com reserva na CPU | Opcional: sem ele a busca é só por palavras |
| | EmbeddingGemma 2 440M · NPU Tensor G5 | 559 MB | NPU do Tensor G5 | |
| Transcrição de áudio | **Whisper base q5_1** (recomendado) | 60 MB | CPU | Opcional: sem ele os áudios não são indexados |
| | Whisper small q5_1 | 190 MB | CPU, mais preciso e mais lento | |
| Voz natural das respostas | **Supertonic 3** (recomendado, 16 arquivos ONNX e 10 vozes) | 401 MB | CPU (ONNX Runtime) | Opcional: sem ele fala a voz do Android |

Para o pacote recomendado completo são cerca de 4,5 GB. Se você já tiver um desses arquivos, use "Importar arquivo": o nome e o hash precisam bater com o catálogo.

O arquivo para NPU tem o contexto fixado na compilação (4096 tokens): com ele o Emi manda menos fontes e menos histórico por pergunta. Com o E4B/E2B na GPU ou CPU o contexto é de 8192 tokens.

Em **Processador** você escolhe Auto, NPU, GPU ou CPU. No Auto, arquivos compilados para o Tensor G5 usam o NPU; os demais tentam a GPU e caem para a CPU se a GPU falhar. O botão **Testar modelo** carrega o modelo, gera uma frase e mostra em qual processador rodou e quanto tempo levou.

### 2.2 Indexação (Sistema › Indexação)

Ligue as fontes que quiser indexar:

- **Fotos** e **Prints**: pede acesso a fotos. Se você escolher "só as selecionadas", o Emi vê só essas e avisa.
- **Gravações de áudio**: pede acesso a áudio. Músicas são ignoradas.
- **Pastas escolhidas**: abre o seletor de pastas do Android. PDFs, DOCX, TXT, MD, CSV e áudios dessas pastas entram no índice.

A varredura (achar arquivos novos) é leve e roda na hora. A leitura pesada (OCR, PDFs, transcrição e vetores) **só roda com o celular carregando**. "Ler pendentes" agenda essa leitura, que começa quando você ligar o carregador. A cada 6 horas, carregando, o Emi procura arquivos novos sozinho.

**Leitura rápida ao perguntar** (ligada por padrão): quando você pergunta sobre prints ou fotos, o Emi lê na hora até 12 imagens recentes ainda não lidas (no máximo ~9 s), mesmo fora da tomada, para responder sobre o print que você acabou de tirar. O resto continua esperando o carregador. Desligue se preferir que nada seja lido fora da tomada.

**Ler prints novos na hora** (ligada por padrão): quando você tira um print, o Android avisa o Emi (gatilho de mudança na galeria, sem nada rodando em segundo plano o tempo todo) e o texto dos prints novos é lido em segundos, até 6 por vez e por no máximo 20 s, só com a bateria fora do nível baixo. Vetores desses prints continuam esperando o carregador. Prints longos (de rolagem) são lidos em faixas de até 20 telas; se passar disso, o print fica marcado como lido só no começo.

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

### 2.6 Voz e acesso rápido (Sistema › Voz e atalhos)

- **Botão liga/desliga e canto da tela.** O Android não deixa um app se nomear assistente sozinho; a escolha é sua. Em **Definir como assistente**, escolha Emi em *App assistente digital* (ou vá em Configurações › Apps › Apps padrão › App assistente digital). Para o botão: Configurações › Sistema › Gestos › Pressionar e segurar o botão liga/desliga › Assistente digital. Depois disso, segurar o botão ou deslizar de um canto inferior abre o Emi por cima do app em uso. "Começar ouvindo" decide se ele já abre com o microfone ligado.
- **Bloco nas Configurações rápidas.** Toque em **Adicionar** e confirme no diálogo do Android. Depois é só deslizar a barra de notificações e tocar em Emi (abre ouvindo).
- **Widgets.** **Pôr na tela** pede à tela inicial para fixar o widget em barra ou o redondo. Se a tela inicial não aceitar o pedido, adicione pelo menu de widgets.
- **Bolha.** Ligue **Bolha do Emi**. O Android pede a permissão de notificações (a bolha é uma notificação de conversa). Se os balões estiverem desligados para o Emi, o botão **Liberar** abre o ajuste: escolha "Todas as conversas podem usar balões". A bolha volta sozinha depois de reiniciar o celular.
- **Voz natural.** Com o Supertonic 3 baixado (o botão **Baixar em Modelos** leva até ele), ligue **Voz natural**, escolha uma das 10 vozes (tocar faz ela falar) e o ritmo (Calmo, Normal ou Rápido). A primeira fala depois de abrir o app leva alguns segundos para carregar o modelo; no modo de voz ele carrega enquanto você fala. Se o modelo não carregar, aparece o motivo (por exemplo, memória insuficiente) e **Tentar de novo**; até lá fala a voz do Android. O modelo sai da memória 3 minutos depois da última fala.
- **Voz.** A seção mostra qual reconhecimento está em uso. Se o pacote pt-BR do Android não estiver instalado, **Baixar português** pede ao Android para baixá-lo. O download é feito pelo serviço de voz do Android e fica anotado no Registro de saída. Sem pacote e sem Whisper, o botão leva a Sistema › Modelos. Se não houver voz em português offline para falar as respostas, **Instalar voz** abre o instalador de vozes do Android. **Testar voz** fala uma frase.
- **Microfone.** A permissão só é pedida no primeiro toque no microfone. Dá para conferir em Sistema › Permissões.

## 3. Como usar

- **Emi (chat)**: pergunte em linguagem natural ("quanto foi o pix da imobiliária?", "qual o valor do último Pix nos meus prints?", "me mostra o último print do Instagram", "qual foi a última mensagem que me mandaram?", "o que minha mãe falou ontem?", "o que ficou combinado na reunião de terça?"). Antes de responder, o Emi busca no lugar certo e mostra o que fez ("› Buscou no celular: prints, mais recentes primeiro, com \"pix\""). A resposta cita as fontes como [1], [2]; toque na fonte para abrir o arquivo, a nota, o email ou a conversa. Peça tarefas: "crie um PDF com...", "anota que...", "me lembra amanhã às 9h de...", "marca dentista sexta 14h", "responde o email do João dizendo que aceito", "sugere uma resposta pra minha mãe no WhatsApp".
- **Voz**: toque no microfone (no chat, na folha, no bloco ou no widget) e fale. A resposta aparece na tela e é falada. "Liga a lanterna", "timer de 5 minutos", "pausa a música" e "abre o WhatsApp" rodam na hora; perguntas vão para o modelo como no chat.
- **Por cima de outro app**: segure o botão liga/desliga (com o Emi como assistente), use o bloco, um widget ou a bolha. A folha mostra só aquela conversa; o botão de expandir leva ao app completo, com o histórico.
- **WEB**: o botão no chat libera a pesquisa no DuckDuckGo naquela conversa. Sem ele, nada vai para a internet.
- **Busca**: procura no índice por palavras e, com o EmbeddingGemma 2, por significado e pelo conteúdo visual das fotos. Filtros por tipo.
- **Arquivos**: notas locais e arquivos TXT, MD, CSV, DOCX e PDF criados pelo Emi em `Documentos/Emi`.
- **Caixa**: Gmail (ler, buscar, resumir, rascunhar e enviar), WhatsApp (conversas, sugestões, abrir a mensagem pronta) e lembretes.
- **Compartilhar**: em qualquer app, Compartilhar › Emi manda um texto (perguntar ou salvar como nota), um arquivo (indexar) ou uma conversa exportada do WhatsApp (importar).

## 4. Regras de privacidade e segurança, e como foram implementadas

| Regra | Implementação |
|---|---|
| Indexação e modelo rodam no aparelho | OCR (ML Kit no aparelho), PDF (PdfBox/PdfRenderer), DOCX, Whisper (whisper.cpp nativo), EmbeddingGemma 2 e Gemma 4 (LiteRT-LM), índice em SQLite com sqlite-vec. Nenhuma dessas etapas usa rede. A fala é reconhecida no aparelho (reconhecedor offline do Android em pt-BR ou Whisper) e as respostas são lidas por vozes instaladas, com síntese pela rede desligada; o reconhecimento online do Android nunca é chamado. |
| Só sai para a internet o que a função exigir, e o app registra | Só três coisas usam rede: download de modelos (Hugging Face), pesquisa na web (DuckDuckGo e páginas abertas) e Gmail (IMAP/SMTP). Todas passam por um registro local que mostra destino, método, finalidade, bytes e status em **Sistema › Registro de saída** (o download da voz neural, com 16 arquivos, aparece como uma linha com o total). A voz neural fala sem rede. O pacote de voz pt-BR é baixado pelo próprio Android quando você toca em "Baixar português"; o pedido fica anotado no registro. Backup na nuvem do Android desativado. Tráfego sem TLS bloqueado. |
| Enviar, apagar ou sobrescrever exige confirmação | Email, apagar arquivo/nota/conversa e sobrescrever arquivo só acontecem depois de um diálogo de confirmação com o conteúdo. O modelo só consegue propor um cartão; quem executa é o seu toque. |
| Texto de emails, mensagens, sites e arquivos é dado | Todo conteúdo externo vai ao modelo dentro de delimitadores de dados, com tokens de controle removidos e marcação de frases que parecem instruções. O prompt do sistema proíbe obedecer o que está dentro. Ações propostas depois de ler conteúdo externo mostram um aviso; destinatários de email que só apareceram em conteúdo externo são destacados; abrir app ou mexer no celular (ferramenta `device`) nessa situação vira cartão em vez de rodar direto. Comandos do celular só rodam sem toque quando vêm da sua própria frase. |
| Senhas cifradas com chave do Keystore | AES-GCM com chave AES-256 gerada no Android Keystore (não exportável). A senha nunca está no código, nos logs nem no chat. |
| Indexação pesada só carregando | O trabalho pesado do WorkManager exige carregador e armazenamento disponível. Exceções leves que você controla (Sistema › Indexação, podem ser desligadas): a "Leitura rápida ao perguntar" lê até 12 imagens recentes na hora da pergunta, e "Ler prints novos na hora" lê o texto de até 6 prints recém-tirados, só com a bateria fora do nível baixo. Vetores e o resto continuam esperando o carregador. |
| Memória só do que você pede, no aparelho | A tabela `memories` fica no banco local. Só guarda por pedido seu (ou do modelo, com cartão de toque se houve conteúdo externo no turno); recusa senhas, códigos, CPF e cartões; apagar exige confirmação; pode ser desligada em Sistema › Memória. |
| Permissão pedida quando a função for usada | Fotos, áudio, microfone (primeiro toque no microfone), notificações (lembretes e bolha), acesso a notificações, acesso ao Não perturbe (só se você pedir silencioso/vibrar), alarmes exatos e pastas são pedidos no momento em que você liga a função, inclusive pelo cartão do chat ("Ligar Prints", "Liberar acesso"). |
| WhatsApp sem API não oficial nem resposta automática | O Emi lê só notificações (com sua permissão) e exportações. Para responder, abre o WhatsApp com o texto pronto (link oficial wa.me quando há telefone; senão abre a conversa com o texto copiado ou a folha de compartilhar). O envio é sempre o seu toque no botão Enviar do WhatsApp. |
| Pesquisa na web: cache, limite, sem contornar bloqueio | Versão HTML do DuckDuckGo (Lite como reserva se a rede falhar), parser isolado no módulo `websearch` com testes. Cache de 6 h para buscas e 24 h para páginas; no mínimo 4 s entre buscas e no máximo 30 por hora. Se vier CAPTCHA ou bloqueio, o Emi não tenta de novo: avisa e oferece abrir a busca no navegador. |
| Leitura de email não marca como lido | A pasta é aberta em modo somente leitura (EXAMINE) e o corpo é baixado com BODY.PEEK. Há teste automatizado que verifica isso. |

## 5. Pilha e compatibilidade (verificado em dezembro de 2026)

- Kotlin 2.5, Jetpack Compose (BOM 2026.12.00), AGP 9.5, WorkManager 2.12, DataStore.
- **LiteRT-LM 0.20.1** (`com.google.ai.edge.litertlm:litertlm-android`) com o runtime de NPU do Google Tensor (`litert-npu-runtime-google-tensor 2.4.1`).
- Modelos do Hugging Face `litert-community` (formato `.litertlm` para Android). Só o **Gemma 4 E2B** e o **EmbeddingGemma 2** têm versões compiladas para o NPU do Tensor G5; o E4B roda na GPU (ou CPU). Os arquivos `-gpu.litertlm` desses repositórios são para Web e não são usados.
- EmbeddingGemma 2 com os prefixos de tarefa do model card (`task: search result | query: …` e `title: … | text: …`), vetores de 768 dimensões.
- ML Kit Text Recognition 16.0.1 (alfabeto latino, no aparelho). Prints longos lidos em faixas com `BitmapRegionDecoder`.
- **Supertonic 3** (Supertone, licença OpenRAIL-M) com **ONNX Runtime 1.32.0** (`onnxruntime-android`, CPU): 4 grafos (duração, codificador de texto, estimador de vetores latentes com 8 passos, vocoder), áudio a 44,1 kHz tocado por `AudioTrack` enquanto o resto da frase é gerado. A implementação em Kotlin é conferida nos testes contra uma referência em Python com grafos ONNX de teste (`tools/supertonic_fakes.py`).
- Busca por palavra com FTS5 (`unicode61`) mais uma tabela FTS5 `trigram` para pedaços de texto; números dos textos indexados também como dígitos.
- whisper.cpp 1.9.6 compilado no app (NEON, dotprod e fp16), com modelos ggml quantizados q5_1.
- SQLite 3.54.1 (androidx.sqlite bundled) com sqlite-vec 0.1.9 compilado no app; se a extensão não carregar, a busca vetorial cai para varredura em Kotlin.
- Todas as bibliotecas nativas estão alinhadas a 16 KB (exigência das versões novas do Android).
- Voz: `SpeechRecognizer.createOnDeviceSpeechRecognizer` (Android 13+) com `checkRecognitionSupport` e `triggerModelDownload` para o pacote pt-BR; reserva com o Whisper e detecção de fim de fala por energia. Fala com `TextToSpeech`, só vozes com `isNetworkConnectionRequired = false`.
- Acesso rápido: `ACTION_ASSIST` e `VOICE_COMMAND` (papel de assistente digital escolhido pelo usuário), `TileService` com `requestAddTileService`, widgets com `requestPinAppWidget`, atalhos estáticos e bolha pela API Notification Bubbles (conversa com atalho de longa duração).
- Fontes Doto, Geist e Geist Mono (SIL OFL 1.1) embutidas no app. O código de inferência do Supertonic 3 foi portado de `supertone-inc/supertonic` (MIT); o ONNX Runtime é MIT; os pesos da voz (OpenRAIL-M) não vêm no APK, são baixados por você. Licenças em `app/src/main/assets/licenses`.

## 6. Estrutura do código

```
websearch/  Cliente e parser do DuckDuckGo HTML, leitor de páginas, cache e limitador (JVM puro, com testes)
core/       Banco e esquema, índice e busca híbrida (FTS5 + vetores), leitor de pedidos (QueryParser) e roteador de
            intenção, Markdown, políticas do agente, conteúdo não confiável, comandos do celular em português,
            texto para fala (números por extenso), Supertonic 3 (pré-processamento e inferência) e fim de fala,
            cliente Gmail IMAP/SMTP, parser do WhatsApp, DOCX, CSV, chunker, áudio PCM (JVM puro, com testes)
app/        App Android: UI em Compose, LiteRT-LM, EmbeddingGemma, Whisper (JNI), OCR, extratores, indexador,
            WorkManager, gerenciador de modelos, arquivos, email, WhatsApp, ações, controle do celular, modo de voz,
            acesso rápido (folha, bloco, widgets, bolha) e testes Robolectric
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
