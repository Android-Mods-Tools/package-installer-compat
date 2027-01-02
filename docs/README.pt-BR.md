# Package Installer Compatibility

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/package-installer-compat?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/package-installer-compat/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/package-installer-compat/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/package-installer-compat/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/package-installer-compat?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/package-installer-compat/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · Português (Brasil) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Um módulo Vector com chaves no aplicativo para controlar restrições de compatibilidade na instalação. Aplica-se a instalações por gerenciadores de arquivos, lojas e ADB.

## Instalação e atualizações

Compatível apenas com dispositivos `arm64-v8a` com Android 15 (API 35) ou superior. Requer root e uma compilação do Vector com suporte à libxposed API 102.

1. Instale ou atualize o módulo usando o APK assinado em [GitHub Releases](https://github.com/Android-Mods-Tools/package-installer-compat/releases) ou pelo [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager).
2. Ative o módulo no Vector para **Sistema Android**, **Instalador do pacote**, **Galaxy Store** e **Google Play Store**. Recarregue o framework uma vez na configuração inicial.
3. Ative as chaves necessárias no aplicativo. As alterações passam a valer para instalações seguintes.

## Chaves

| Chave | Efeito | Padrão |
| --- | --- | --- |
| Permitir instalação com target SDK baixo | Remove a rejeição causada apenas por um target SDK antigo | Desativado |
| Permitir alteração de assinatura para todos os apps | Permite atualizar com APK assinado por certificado diferente e redeclarar permissões próprias do app. Também se aplica às verificações locais de certificado na Galaxy Store e Google Play Store | Desativado |
| Permitir downgrade para todos os apps | Remove a rejeição comum de downgrade de versão e revisão | Desativado |
| Ignorar verificação do Play Protect para todos os apps | Ignora a verificação de aplicativos durante a instalação | Desativado |
| Explicar erros de instalação | Exibe o motivo específico e o código de falha no instalador do sistema | Ativado |

As chaves de alteração de assinatura e downgrade podem ser usadas juntas. Seleções individuais de APK e pacotes de versões anteriores não são migradas automaticamente para as opções globais. Como essas opções vêm desativadas por padrão, ative as que precisar após atualizar.

Apps do sistema, UIDs compartilhados, APEX e outras estruturas não suportadas permanecem excluídos quando o hook correspondente não puder tratá-los com segurança. A validação da assinatura do próprio APK, o modelo de permissões, o sandbox e as políticas do dispositivo continuam ativos. Uma versão mais antiga pode não conseguir ler dados gravados por uma versão mais nova. O módulo não faz a loja oferecer uma atualização inexistente no servidor.

## Cache do DexKit e proteção contra falhas

- **Resultados em cache** — O módulo resolve os alvos de hook do Instalador do pacote, Google Play Store e Galaxy Store por recurso e armazena o cache conforme o APK alvo, a compilação do sistema e a versão do módulo. Erros temporários de análise nunca são salvos como alvo ausente.
- **Análise do sistema** — O aplicativo analisa `services.jar` e compartilha os resultados com o Sistema Android (`system_server`) por meio das preferências, evitando reanálises a cada inicialização. Após atualizar o sistema ou um app alvo, abra o aplicativo uma vez para atualizar o cache.
- **Status da proteção** — Falhas repetidas na inicialização pausam automaticamente os hooks apenas do host afetado. A verificação de `ApplicationExitInfo` evita que encerramentos normais sejam contados como falhas. A seção **Proteção contra falhas** lista os hosts pausados (`system_server`, Instalador do pacote, Google Play Store ou Galaxy Store). O status de cada host é salvo em armazenamento criptografado do dispositivo (DE) para compatibilidade com Direct Boot.
- **Redefinição da proteção** — Atualizar o módulo, a compilação do sistema ou o APK alvo limpa automaticamente o bloqueio correspondente. Você também pode tocar em **Redefinir proteção contra falhas** para limpar todos os bloqueios manualmente. Reinicie os apps afetados após redefinir; para `system_server`, reinicie o dispositivo.

## Idiomas suportados

O aplicativo oferece suporte completo a 10 idiomas e se integra à configuração de idioma por aplicativo do Android 13+ (`android:localeConfig`):

- 日本語 (`ja`)
- English (`en`)
- 한국어 (`ko`)
- 简体中文 (`zh-CN`)
- 繁體中文 (`zh-TW`)
- Русский (`ru`)
- Português (Brasil) (`pt-BR`)
- Bahasa Indonesia (`id`)
- Türkçe (`tr`)
- Español (`es`)

## Aparência e licenças

O aplicativo usa Material 3 (DayNight). A opção **Material You** (Dynamic Color) acompanha as cores do papel de parede e vem ativada por padrão; quando desativada ou sem suporte no dispositivo, usa o tema azul padrão.

Este aplicativo é distribuído sob a [MIT License](../LICENSE). Os avisos de terceiros estão disponíveis em [NOTICE.md](../NOTICE.md) e em **Licenças de código aberto** no aplicativo.

A tela de licenças em tela cheia separa o aplicativo das bibliotecas, permite pesquisar por nome, licença ou ID, alternar entre **Texto da licença** e **Avisos** e copiar o texto exibido.

## Desenvolvimento

Utiliza JDK 27, Android SDK 37.2 e Build Tools 37.0.0. As configurações de SDK são `minSdk 35`, `targetSdk 37` e `compileSdk 37.2`.

O APK de lançamento tem como alvo apenas `arm64-v8a` e mantém somente os 10 idiomas suportados (`en`, `ja`, `ko`, `zh-rCN`, `zh-rTW`, `ru`, `pt-rBR`, `in`, `tr`, `es`) para excluir traduções não utilizadas de dependências. A compilação ativa redução de código e recursos com R8, remove metadados desnecessários e armazena bibliotecas JNI sem compressão para carregamento direto a partir do APK (`useLegacyPackaging = false`).

Verifique com `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` e gere o APK assinado com `bash tools/build-release.sh`. Consulte as [notas de desenvolvimento](development.md).

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
