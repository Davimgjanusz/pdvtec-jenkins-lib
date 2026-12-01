import br.com.pdvtec.PdvValidator

/**
 * Step `executarOndaPdv`: orquestra o ciclo completo e seguro de atualizacao
 * de um PDV em um agente.
 *
 * Fluxo: backupPdv -> atualizarPdv -> healthcheckPdv. Se qualquer etapa
 * falhar, aciona rollbackPdv e relanca a excecao original, para que o estagio
 * no Jenkinsfile seja marcado como FAILURE. Um rollback bem-sucedido NAO
 * transforma a onda em verde: a loja voltou ao estado anterior, mas a
 * atualizacao fracassou e alguem precisa olhar.
 *
 * Decisoes de CPS aplicadas aqui:
 *  - As variaveis que atravessam os steps assincronos sao String, int e
 *    boolean, todas serializaveis.
 *  - O objeto de excecao capturado atravessa a chamada a `rollbackPdv` (que
 *    contem steps assincronos) antes do `throw`. Isso e seguro porque
 *    `java.lang.Throwable` implementa `Serializable`, e as excecoes do
 *    proprio Jenkins sao projetadas para serem persistidas no estado do
 *    pipeline.
 *  - Os defaults vem de `resources/br/com/pdvtec/config/padroes-pdv.json`
 *    atraves de `libraryResource`. E uma leitura de ~200 bytes, feita uma vez,
 *    e os valores sao extraidos imediatamente para `int`, sem manter o objeto
 *    JSON vivo. Isso respeita a regra de nao fazer processamento pesado nem
 *    parsing de arquivo grande no Controller.
 */
def call(Map config = [:]) {

    // --- Validacao dos parametros obrigatorios ----------------------------
    String versao = config.versao as String
    String sistema = PdvValidator.normalizarSistema((config.sistema ?: 'linux') as String)

    PdvValidator.validarConfiguracao([versao: versao, sistema: sistema])

    boolean rollbackAutomatico = true
    if (config.containsKey('rollbackAutomatico')) {
        rollbackAutomatico = config.rollbackAutomatico as boolean
    }

    // --- Defaults de timeout, lidos do recurso da biblioteca --------------
    Map padroes = carregarPadroes()

    int timeoutBackup = (config.timeoutBackupSegundos ?: padroes.backup) as int
    int timeoutAtualizacao = (config.timeoutAtualizacaoSegundos ?: padroes.atualizacao) as int
    int timeoutHealthcheck = (config.timeoutHealthcheckSegundos ?: padroes.healthcheck) as int
    int timeoutRollback = (config.timeoutRollbackSegundos ?: padroes.rollback) as int

    int retentativas = (config.retentativas ?: 3) as int
    int intervaloSegundos = (config.intervaloSegundos ?: 5) as int

    echo "[executarOndaPdv] Onda iniciada: versao=${versao}, sistema=${sistema}, " +
         "rollbackAutomatico=${rollbackAutomatico}."

    // --- Ciclo da onda -----------------------------------------------------
    try {
        backupPdv(
            versao: versao,
            sistema: sistema,
            scriptPath: config.scriptPathBackup as String,
            timeoutSegundos: timeoutBackup
        )

        atualizarPdv(
            versao: versao,
            sistema: sistema,
            scriptPath: config.scriptPathAtualizacao as String,
            timeoutSegundos: timeoutAtualizacao
        )

        healthcheckPdv(
            sistema: sistema,
            scriptPath: config.scriptPathHealthcheck as String,
            timeoutSegundos: timeoutHealthcheck,
            retentativas: retentativas,
            intervaloSegundos: intervaloSegundos
        )

        echo "[executarOndaPdv] Onda concluida com sucesso: versao ${versao} ativa e validada."

    } catch (Exception err) {
        // Guarda apenas a mensagem como String para o log; a excecao original
        // e preservada para ser relancada ao final.
        String motivo = (err.message ?: err.toString()) as String

        echo "[executarOndaPdv] FALHA na onda da versao ${versao}: ${motivo}"

        if (!rollbackAutomatico) {
            echo '[executarOndaPdv] rollbackAutomatico=false; NENHUM rollback foi executado. ' +
                 'O PDV pode estar em estado inconsistente e exige intervencao manual.'
            throw err
        }

        try {
            rollbackPdv(
                sistema: sistema,
                scriptPath: config.scriptPathRollback as String,
                timeoutSegundos: timeoutRollback
            )
            echo '[executarOndaPdv] Rollback concluido. A onda segue marcada como FAILURE, ' +
                 'porque a atualizacao nao foi aplicada.'
        } catch (Exception erroRollback) {
            // O rollback tambem falhou: este e o pior cenario, e precisa
            // aparecer no log de forma inequivoca. Ainda assim relancamos a
            // excecao ORIGINAL, que explica a causa raiz da onda ter falhado.
            String motivoRollback = (erroRollback.message ?: erroRollback.toString()) as String
            echo '=============================================================='
            echo "[executarOndaPdv] ATENCAO: o ROLLBACK TAMBEM FALHOU: ${motivoRollback}"
            echo '[executarOndaPdv] A loja esta em estado INCONSISTENTE e precisa de ' +
                 'intervencao manual imediata.'
            echo '=============================================================='
        }

        // Relanca a falha original para o estagio ficar vermelho.
        throw err
    }
}

/**
 * Le os timeouts padrao do recurso estatico da biblioteca.
 *
 * Os valores sao convertidos para `int` e devolvidos em um Map simples, para
 * que nenhum objeto de parser JSON permaneca vivo no estado do pipeline.
 * Se o recurso nao puder ser lido (ou o plugin pipeline-utility-steps nao
 * estiver instalado), cai para os mesmos valores em codigo, com aviso no log.
 */
private Map carregarPadroes() {
    try {
        String conteudo = libraryResource('br/com/pdvtec/config/padroes-pdv.json')
        Map dados = readJSON(text: conteudo)
        return [
            backup      : (dados.timeoutBackupSegundos ?: 120) as int,
            atualizacao : (dados.timeoutAtualizacaoSegundos ?: 300) as int,
            healthcheck : (dados.timeoutHealthcheckSegundos ?: 60) as int,
            rollback    : (dados.timeoutRollbackSegundos ?: 180) as int
        ]
    } catch (Exception err) {
        echo '[executarOndaPdv] AVISO: nao foi possivel ler padroes-pdv.json ' +
             "(${err.message}); usando os timeouts padrao em codigo."
        return [backup: 120, atualizacao: 300, healthcheck: 60, rollback: 180]
    }
}
