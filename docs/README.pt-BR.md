# HomePod Bridge

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/HomePodBridge?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/HomePodBridge/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/HomePodBridge/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/HomePodBridge/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/HomePodBridge?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/HomePodBridge/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | **Português (BR)** | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

Um aplicativo Android e módulo Vector (Xposed) que transmite o áudio do Android para um HomePod / HomePod mini via **AirPlay 2**. Requer **Android 15 (API 35) ou posterior**.

O HomePod Bridge funciona em dispositivos Galaxy (One UI) e em aparelhos Android baseados em AOSP de outros fabricantes (como arrows). Ele nunca modifica nem faz hook em apps de reprodução como o Apple Music: registra os HomePods como rotas de mídia do Android, captura o áudio através da System UI e o transmite via AirPlay 2. O compartilhamento normal não usa o microfone (apenas um teste explícito de medição de latência para desenvolvimento o acessa brevemente, e o áudio do microfone nunca é enviado ao HomePod).

---

## Principais recursos

- **Integração com a Saída de Mídia do sistema e lista de transmissão**
  - Publica os HomePods como rotas de mídia do Android para que você possa conectar e voltar o som para o celular diretamente pelo seletor de Saída de Mídia do sistema ou pela lista de transmissão do Apple Music.
- **Dois escopos de captura**
  - **App selecionado**: encaminha apenas o áudio de mídia do aplicativo escolhido.
  - **Dispositivo inteiro**: encaminha a reprodução de todos os apps (música, vídeos, jogos, navegadores, notificações), excluindo microfone e áudio de chamadas.
- **Transmissão de baixa a ultrabaixa latência**
  - Compatível com PCM nativo de baixa latência (`ct=1`) e ALAC (`ct=2`).
  - Compatível com sessões Ambient de baixa latência para HomePod (Ambient LLVAD), reduzindo substancialmente a latência.
  - O **modo de latência ultrabaixa** oferece um campo numérico de latência alvo (`10–2000 ms`) e um controle deslizante (`40–200 ms`, passo de 1 ms, padrão `80 ms`) para ajuste rápido ao seu ambiente Wi-Fi.
- **Otimização de latência Wi-Fi e economia automática de energia em repouso**
  - Ativa automaticamente QoS WMM com prioridade de voz (DSCP EF / AC_VO) e modo Wi-Fi de baixa latência nos perfis de baixa e ultrabaixa latência.
  - Em dispositivos com root, força o modo Wi-Fi de baixa latência do sistema apenas durante a transmissão, reduzindo cortes de áudio em segundo plano e com a tela desligada.
  - **Pausa automaticamente o modo Wi-Fi forçado de baixa latência após 15 segundos de silêncio contínuo com a tela desligada** e **retoma instantaneamente sem reconectar nem redefinir o volume** assim que a tela acende ou qualquer áudio volta a tocar (música, jogos, vídeo, navegador, notificações).
- **Teclas físicas de volume e painel de volume do sistema**
  - No modo Dispositivo inteiro, os controles de volume do celular ajustam o volume do HomePod pelas APIs da System UI sem precisar de serviço de acessibilidade.
- **Metadados de reprodução (Now Playing) e consulta econômica**
  - Envia título da faixa, artista, álbum, capa e posição da reprodução para o HomePod (também visível ao verificar o HomePod pelo iPhone).
  - A atualização de metadados é otimizada para economizar bateria: intervalo de 15 segundos com sessão ativa e recuo escalonado quando não há sessão ativa, evitando despertares desnecessários.
- **Adaptação automática a diferentes dispositivos**
  - Utiliza o caminho dedicado de captura HAL de baixa latência e período curto do mixer (~1,09 ms) em dispositivos compatíveis com root e AIDL Audio HAL.
  - Em dispositivos com HIDL Audio HAL ou configurações `r_submix` fixas em 48 kHz, alterna automaticamente para a captura via System UI com reamostragem em tempo real de 48 kHz → 44,1 kHz.
- **Localização completa em 10 idiomas**
  - Disponível em japonês, inglês, coreano, chinês simplificado, chinês tradicional, russo, português (Brasil), indonésio, turco e espanhol, com suporte ao idioma por aplicativo do Android (`locales_config.xml`).

---

## Requisitos

- **SO / ABI**: Android 15–17 (API 35–37), somente `arm64-v8a`
- **Integração com o sistema (recomendado)**: Vector (ou framework Xposed compatível) configurado apenas para **System UI (`com.android.systemui`)**
- **Acesso root (opcional, recomendado)**:
  - Modo Wi-Fi forçado de baixa latência no sistema e economia automática de energia em repouso
  - Roteamento direto na rede local quando uma VPN está ativa
  - Caminho dedicado de captura HAL e período curto do mixer em dispositivos compatíveis com AIDL Audio HAL
- **Compartilhamento padrão (sem módulo)**: funciona via diálogo padrão de permissão de compartilhamento de áudio do Android dentro do app (sem metadados Now Playing nem integração com botões de volume)
- **Receptor**: HomePod / HomePod mini na mesma rede local configurado para permitir conexões AirPlay na mesma rede
- **Não suportado**: pares estéreo de HomePod, receptores protegidos por senha, redes somente IPv6

---

## Instalação e configuração

Em qualquer um dos modos, instale primeiro o APK de lançamento assinado da versão estável mais recente (`v0.2.39`) pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou em [GitHub Releases](https://github.com/OneUI-Mods/HomePodBridge/releases/latest).

### Modo de integração com o sistema (Recomendado, Android 15–17)

1. Ative o **HomePod Bridge** no Vector e selecione apenas **System UI (`com.android.systemui`)** no escopo.
2. Recarregue a System UI (usando GalaxyReload em dispositivos Galaxy, ou reiniciando a System UI / reiniciando o aparelho em outros dispositivos).
3. Se quiser usar os recursos de root (Wi-Fi de baixa latência forçado, bypass de VPN, captura HAL dedicada), conceda permissão de superusuário ao HomePod Bridge no KernelSU / Magisk.
4. Abra o HomePod Bridge (no Android 17, permita o acesso à rede local quando solicitado).
5. Toque em **Iniciar compartilhamento de áudio** e depois em **Conectar** ao lado de um HomePod (ou selecione-o diretamente no seletor de Saída de Mídia do sistema ou na lista de transmissão do Apple Music).
6. As conexões sempre começam **silenciadas (0%)**. Ajuste o volume pelo app ou pelos controles de volume do sistema.

### Modo de compartilhamento padrão (Sem módulo)

Toque em **Iniciar compartilhamento de áudio**. Se a integração com o sistema não estiver disponível, escolha **Usar compartilhamento padrão** no diálogo exibido. Aprove a solicitação de compartilhamento do Android e selecione um HomePod no app. Dependendo das regras de roteamento do Android, o som também pode sair pelo alto-falante do celular.

---

## Interface e configurações do app

O aplicativo utiliza Material 3 em toda a interface e possui quatro abas: **Conectar**, **Áudio**, **Ajustes** e **Diagnósticos**.

- **Material You** vem ativado por padrão na aba **Ajustes**. Em dispositivos compatíveis, o Dynamic Color adapta as cores do app ao papel de parede; quando desativado ou em aparelhos incompatíveis, o app usa o tema azul padrão.
- **Ajustes → Licenças de código aberto** abre uma lista em tela cheia onde você pode navegar e pesquisar juntas as licenças do aplicativo e de suas bibliotecas de código aberto. Selecione um item para ler o texto completo e toque em **Copiar** para copiá-lo para a área de transferência.

---

## Perfis de áudio e latência

| Perfil | Descrição |
| --- | --- |
| **Padrão** | Buffer pré-envio de `150 ms`, captura padrão de `10 ms` e alvo do receptor de `1500 ms` para máxima estabilidade. |
| **Modo de baixa latência** | Buffer pré-envio de `0 ms`, alvo confortável de `100 ms` no receptor, pacotes de `88 quadros`, prioridade WMM e Wi-Fi de baixa latência automáticos. Usa captura HAL dedicada e período do mixer de ~`1,09 ms` em dispositivos compatíveis com root. |
| **Latência ultrabaixa** | Buffer pré-envio de `0 ms`, pacotes de `88 quadros (2,00 ms)`, PCM nativo de baixa latência, sessão Ambient LLVAD e Wi-Fi de baixa latência automático. Ajuste o atraso alvo diretamente na aba **Áudio** pelo campo numérico (`10–2000 ms`) ou controle deslizante (`40–200 ms`, padrão `80 ms`). |
| **Alta qualidade · Lossless** | Preserva áudio estéreo `44,1 kHz / 16 bits` sem perdas com margens generosas de estabilidade de `150 / 10 / 1500 ms`. |
| **Totalmente manual** | Desativa substituições de predefinições. Configure cada parâmetro em **Ajustes → Configurações manuais** e toque em **Aplicar** para reconectar uma vez. Os valores manuais salvos são mantidos ao alternar entre perfis. |

### Parâmetros manuais

| Configuração | Faixa suportada |
| --- | --- |
| Buffer pré-envio | `0–300 ms` |
| Bloco de captura padrão | `2–40 ms` |
| Período do mixer do caminho dedicado | `1,09–21,04 ms` (arredondado para o passo mais próximo entre os 21 suportados) |
| Alvo de espera da captura dedicada | `1,45–18,14 ms` (`64–800` quadros) |
| Alvo de buffer do celular (caminho padrão) | `0` (desativado), `928` ou `1856` quadros |
| Quadros por pacote | `44`, `88` ou `352` (os caminhos padrão e de fallback usam `88` em baixa latência e `352` nos demais casos) |
| Formato de áudio | Não compactado (PCM nativo de baixa latência `ct=1` ou ALAC `ct=2`) / compactação ALAC sem perdas |
| Tipo de sessão AirPlay | Mídia padrão / Ambient de baixa latência (Ambient LLVAD; fallback automático se não suportado) |
| Espera mín./máx. de recepção e deslocamento de reprodução | `0–2000 ms` cada (máx. ≥ mín.) |

> [!NOTE]
> O limite mínimo utilizável de latência depende da sua rede Wi-Fi e do receptor (valores abaixo de ~`55 ms` costumam resultar em silêncio, e valores menores são mais sensíveis ao jitter). Os alvos configurados não representam a medição total de latência ponta a ponta até o alto-falante.

---

## Diagnósticos

A aba **Diagnósticos** exibe as etapas de preparação da conexão, erros de envio UDP, retransmissões, entregas atrasadas, tempo estimado de trânsito no pipeline e o estado do Wi-Fi de baixa latência (incluindo ativo vs. economia automática de energia em silêncio durante o repouso). Segmentos não mensuráveis, como propagação unidirecional por Wi-Fi e processamento interno do HomePod, são claramente marcados como não medidos em vez de somados a partir das metas de buffer.

---

## Comportamento na inicialização e compatibilidade com atualizações

- **Primeiro desbloqueio após a inicialização**: a inicialização dos hooks aguarda por eventos o primeiro desbloqueio do usuário após o boot e nunca se repete em bloqueios comuns de tela, preservando economia de energia e segurança.
- **Proteção contra falhas da System UI** (`SystemUiCrashGuard`) pausa automaticamente os hooks da System UI do HomePod Bridge caso detecte 3 encerramentos inesperados da System UI em 10 minutos.
  - Quando a proteção for ativada, verifique o banner na aba **Conectar** ou acesse **Ajustes → Proteção contra falhas da System UI** para consultar o status.
  - Para retomar, toque em **Redefinir proteção** em qualquer um dos locais e recarregue a System UI. Se você atualizar o módulo, o SO ou a System UI, recarregar a System UI remove a pausa automaticamente. Em dispositivos Galaxy, use o GalaxyReload.
- **Após uma atualização do SO ou da System UI**, abra o HomePod Bridge uma vez. Em dispositivos com a biblioteca de volume da One UI, o DexKit resolve dinamicamente os símbolos necessários para o controle de volume. As versões do módulo, do SO e da System UI determinam a geração de cache utilizada, e o app verifica a integridade dos resultados em cache antes de reutilizá-los.
  - Se não for possível identificar um alvo de forma inequívoca, o app desativa automaticamente apenas o recurso afetado. Em dispositivos sem a biblioteca de volume da One UI, ele alterna automaticamente para as interfaces padrão do AOSP detectadas.

---

## Desenvolvimento e compilação

Utiliza JDK 27, Android SDK / Build Tools 37, NDK `30.0.16248370` e CMake `4.1.2`.

Para manter o APK de lançamento compacto, a compilação aplica redução de código e recursos com R8 e otimização de tamanho para binários nativos (`-Os`), empacota bibliotecas nativas apenas para `arm64-v8a` e inclui somente os 10 idiomas suportados (`en`, `ja`, `ko`, `zh-CN`, `zh-TW`, `ru`, `pt-BR`, `id`, `tr`, `es`).

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 tools/check_apk.py app/build/outputs/apk/release/app-release-unsigned.apk
```

Consulte:
- [Ambiente de compilação](build-environment.md)
- [Registro de desenvolvimento (japonês)](development.md)
- [Guia de lançamento](releasing.md)

---

## Licença

Licenciado sob **Apache-2.0**. O transporte AirPlay 2 usa [airplay2-sender-cpp](https://github.com/akustikrausch/airplay2-sender-cpp) no commit registrado em [UPSTREAM.txt](../third_party/airplay2-sender-cpp/UPSTREAM.txt). As licenças e avisos de direitos autorais do Mbed TLS, do codec Apple ALAC e de outros componentes estão disponíveis no app em **Ajustes → Licenças de código aberto**.

Nenhum código-fonte ou APK do AirMusic foi reutilizado. Não é afiliado à Apple, Samsung, FCNT, AirMusic ou Vector.

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
