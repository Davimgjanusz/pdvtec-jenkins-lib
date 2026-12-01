package br.com.pdvtec

import com.cloudbees.groovy.cps.NonCPS

/**
 * Validadores de entrada da biblioteca de automacao de PDV da PDVTEC.
 *
 * Todo valor que chega de um parametro de build, de um manifesto de lojas ou
 * de um Map passado pelo Jenkinsfile atravessa esta classe ANTES de chegar a
 * um step `sh` ou `powershell`. O objetivo e duplo:
 *
 *  1. Seguranca: impedir injecao de comando. Um parametro como
 *     `1.0.0; rm -rf /` jamais deve ser interpolado em uma linha de shell.
 *  2. Falhar cedo e alto: um nome de sistema errado precisa estourar na
 *     validacao, com mensagem clara, e nao virar um `if` silencioso que
 *     simplesmente nao executa nada no agente.
 *
 * Notas de CPS (Continuation-Passing Style):
 *
 *  - A classe implementa `Serializable` porque instancias de classes de
 *    `src/` podem ficar vivas no estado do pipeline, que o Jenkins serializa
 *    em disco para retomar o build apos um reinicio do Controller.
 *  - Todos os metodos sao anotados com `@NonCPS`: sao logica Groovy pura, nao
 *    invocam nenhum step do Jenkins, e usam internamente objetos NAO
 *    serializavel (o `Matcher` produzido pelo operador `==~`). Sem `@NonCPS`
 *    a transformacao CPS tentaria suspender o metodo no meio e poderia tentar
 *    serializar esse `Matcher`, resultando em
 *    `java.io.NotSerializableException: java.util.regex.Matcher`.
 *  - Por isso, nenhum `Matcher` escapa destes metodos: eles retornam sempre
 *    `boolean` ou `String`.
 */
class PdvValidator implements Serializable {

    /** Exigido por Serializable: evita incompatibilidade entre builds retomados. */
    private static final long serialVersionUID = 1L

    /**
     * Versao aceita: apenas letras, digitos, ponto, underscore e hifen.
     * Rejeita, por construcao, espaco, `;`, `&`, `|`, `$`, backtick, aspas,
     * barra e qualquer outro metacaractere de shell.
     */
    private static final String PADRAO_VERSAO = '^[a-zA-Z0-9._-]+$'

    /**
     * Caminho de script aceito: segmentos simples separados por `/`.
     * Rejeita caminho absoluto, `..` e metacaracteres de shell.
     */
    private static final String PADRAO_CAMINHO = '^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$'

    /** Tamanho maximo de uma versao, para evitar entrada absurda em log e linha de comando. */
    private static final int TAMANHO_MAXIMO_VERSAO = 64

    /** Sistemas operacionais suportados pelos scripts de PDV. */
    private static final List<String> SISTEMAS_SUPORTADOS = ['linux', 'windows'].asImmutable()

    /**
     * Valida a versao do pacote a ser aplicado no PDV.
     *
     * @param versao valor recebido do parametro de build ou do Jenkinsfile.
     * @return `true` somente se a versao for segura para uso em linha de comando.
     */
    @NonCPS
    static boolean isVersaoValida(String versao) {
        if (versao == null) {
            return false
        }
        String valor = versao.trim()
        if (valor.isEmpty() || valor.length() > TAMANHO_MAXIMO_VERSAO) {
            return false
        }
        // `..` e sintaticamente aceito pelo conjunto de caracteres do padrao,
        // mas permitiria travessia de diretorio quando a versao e usada para
        // montar um caminho de pacote. Barrado explicitamente.
        if (valor.contains('..')) {
            return false
        }
        // `==~` devolve boolean; o Matcher interno nao escapa deste metodo.
        return valor ==~ PADRAO_VERSAO
    }

    /**
     * Normaliza e valida o nome do sistema operacional do PDV.
     *
     * @param sistema `linux` ou `windows`, em qualquer combinacao de caixa.
     * @return o nome em minusculas.
     * @throws IllegalArgumentException se o sistema nao for suportado.
     */
    @NonCPS
    static String normalizarSistema(String sistema) {
        if (sistema == null || sistema.trim().isEmpty()) {
            throw new IllegalArgumentException(
                "Parametro 'sistema' e obrigatorio. Valores aceitos: ${SISTEMAS_SUPORTADOS.join(', ')}.")
        }
        String valor = sistema.trim().toLowerCase(Locale.ROOT)
        if (!SISTEMAS_SUPORTADOS.contains(valor)) {
            throw new IllegalArgumentException(
                "Sistema '${sistema}' nao suportado. Valores aceitos: ${SISTEMAS_SUPORTADOS.join(', ')}.")
        }
        return valor
    }

    /**
     * Valida um caminho relativo de script antes de interpola-lo em um step
     * `sh` ou `powershell`.
     *
     * @param caminho caminho relativo ao workspace, por exemplo
     *        `scripts/linux/backup-pdv.sh`.
     * @return `true` se o caminho for relativo, sem `..` e sem metacaractere.
     */
    @NonCPS
    static boolean isCaminhoScriptValido(String caminho) {
        if (caminho == null) {
            return false
        }
        String valor = caminho.trim()
        if (valor.isEmpty() || valor.startsWith('/') || valor.contains('..')) {
            return false
        }
        return valor ==~ PADRAO_CAMINHO
    }

    /**
     * Valida de uma vez a configuracao recebida por um step da biblioteca.
     *
     * Verifica a presenca dos campos obrigatorios `versao` e `sistema` e
     * delega aos validadores especificos.
     *
     * @param config Map vindo do Jenkinsfile.
     * @throws IllegalArgumentException com mensagem acionavel em qualquer falha.
     */
    @NonCPS
    static void validarConfiguracao(Map config) {
        if (config == null || config.isEmpty()) {
            throw new IllegalArgumentException(
                'Configuracao ausente. Informe ao menos [versao: ..., sistema: ...].')
        }

        if (!config.containsKey('versao')) {
            throw new IllegalArgumentException("Campo obrigatorio ausente: 'versao'.")
        }
        if (!config.containsKey('sistema')) {
            throw new IllegalArgumentException("Campo obrigatorio ausente: 'sistema'.")
        }

        String versao = config.versao as String
        if (!isVersaoValida(versao)) {
            throw new IllegalArgumentException(
                "Versao invalida: '${versao}'. Use apenas letras, digitos, ponto, underscore " +
                "e hifen (ate ${TAMANHO_MAXIMO_VERSAO} caracteres), sem '..'.")
        }

        // Lanca IllegalArgumentException por conta propria se o sistema for invalido.
        normalizarSistema(config.sistema as String)

        if (config.containsKey('scriptPath') && !isCaminhoScriptValido(config.scriptPath as String)) {
            throw new IllegalArgumentException(
                "Caminho de script invalido: '${config.scriptPath}'. " +
                'Use um caminho relativo ao workspace, sem ".." e sem metacaracteres.')
        }
    }

    /**
     * Caminho padrao do script de uma etapa, conforme o sistema operacional.
     *
     * @param etapa `backup`, `atualizar`, `healthcheck` ou `rollback`.
     * @param sistema `linux` ou `windows`, ja normalizado.
     * @return caminho relativo ao workspace do agente.
     */
    @NonCPS
    static String caminhoPadrao(String etapa, String sistema) {
        String so = normalizarSistema(sistema)
        if (so == 'linux') {
            return "scripts/linux/${etapa}-pdv.sh".toString()
        }
        return "scripts/windows/${etapa}-pdv.ps1".toString()
    }
}
