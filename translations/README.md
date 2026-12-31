# Translations

FastAsyncWorldEdit ships with English. To add another language, copy its folder, for example `de`, into
`plugins/FastAsyncWorldEdit/lang` and restart the server. The file is then at `plugins/FastAsyncWorldEdit/lang/de/strings.json`.

Players see the messages in the language of their Minecraft client if it is installed, and in English otherwise.

Every file contains all messages. If you customized English ones, for example the prefix, change them in the language file too.

To update a language, replace its file with the latest version. Keep a copy if you customized any messages.

## Contributing

Changes are welcome as pull requests. To add a language, create a folder named after its language code, for example `fr` or `pt-BR`,
and copy the [English file](../worldedit-core/src/main/resources/lang/strings.json) into it.

* Every file contains all messages. The ones that aren't translated yet are in English. To list them, run
  `./gradlew syncTranslations --info`.
* Keep placeholders such as `{0}` and commands such as `//replace` exactly as they are in English. Colors are set with codes such as
  `&b`. The build checks this.
* When you add, change or remove a message in English, run `./gradlew syncTranslations` and commit the updated translations too.
  Messages you changed are reset to English in all languages. Run it once your English text is final, or commit before you change the
  same message again.

Thank you to all [translators](../CROWDIN_TRANSLATORS.md) who contributed on Crowdin.
