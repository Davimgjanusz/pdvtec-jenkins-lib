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
 *  - Nenhuma leitura de arquivo ou parsing acontece no Controller: os timeouts
 *    padrao sao constantes em codigo, sobrescrevivies pelo Jenkinsfile.
 *
 * IMPORTANTE: os scripts executados por este step (`scripts/linux/*.sh` e
 * `scripts/windows/*.ps1`) vem do repositorio pdvtec-automacao-pdv e sao
 * resolvidos RELATIVOS AO WORKSPACE DO AGENTE. O Jenkinsfile precisa fazer o
 * checkout desse repositorio no agente da loja antes de chamar este step; sem
 * isso, o step falha porque nao encontra os scripts.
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

    // --- Defaults de timeout, em segundos ---------------------------------
    //
    // Os valores vivem aqui, em codigo, de proposito. A alternativa seria ler
    // resources/br/com/pdvtec/config/padroes-pdv.json com libraryResource +
    // readJSON, e ela foi descartada por tres motivos:
    //
    //  1. acrescentaria dependencia do plugin Pipeline Utility Steps apenas
    //     para obter quatro inteiros;
    //  2. faria o parsing na JVM do Controller, contra a regra de manter o
    //     Controller leve;
    //  3. precisaria cair para estes mesmos valores em caso de falha de
    //     leitura, ou seja, nao aumentaria a estabilidade em nada.
    //
    // O padroes-pdv.json permanece no repositorio como especificacao de
    // referencia, para quem escreve Jenkinsfile consultar. Ao alterar um
    // timeout aqui, atualize o JSON no mesmo commit.
    int timeoutBackup = (config.timeoutBackupSegundos ?: 120) as int
    int timeoutAtualizacao = (config.timeoutAtualizacaoSegundos ?: 300) as int
    int timeoutHealthcheck = (config.timeoutHealthcheckSegundos ?: 60) as int
    int timeoutRollback = (config.timeoutRollbackSegundos ?: 180) as int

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
