import br.com.pdvtec.PdvValidator

/**
 * Step `rollbackPdv`: restaura o PDV a partir do ultimo backup gerado no
 * agente e sobe o servico novamente.
 *
 * E a rede de seguranca da onda. Por isso o step registra inicio e conclusao
 * de forma bem visivel no console: quando alguem abrir o log de um build
 * vermelho, precisa identificar em segundos se a loja foi revertida ou se
 * ficou em estado inconsistente.
 *
 * Decisoes de CPS aplicadas aqui:
 *  - Somente String e int atravessam o step assincrono.
 *  - Nao recebe `versao`: o backup ja carrega a versao a restaurar, e inventar
 *    um parametro de versao aqui abriria espaco para reverter para a versao
 *    errada.
 */
def call(Map config = [:]) {

    // --- Leitura e validacao dos parametros -------------------------------
    String sistema = PdvValidator.normalizarSistema((config.sistema ?: 'linux') as String)

    String scriptPath = (config.scriptPath ?: PdvValidator.caminhoPadrao('rollback', sistema)) as String
    if (!PdvValidator.isCaminhoScriptValido(scriptPath)) {
        error "rollbackPdv: caminho de script invalido: '${scriptPath}'."
    }

    int timeoutSegundos = (config.timeoutSegundos ?: 180) as int

    echo '=============================================================='
    echo "[rollbackPdv] INICIANDO ROLLBACK (sistema=${sistema})."
    echo '[rollbackPdv] A instalacao atual sera substituida pelo ultimo backup.'
    echo '=============================================================='

    // --- Execucao no agente ------------------------------------------------
    timeout(time: timeoutSegundos, unit: 'SECONDS') {
        if (sistema == 'linux') {
            sh label: 'Rollback do PDV (Linux)', script: """
                set -eu
                chmod +x '${scriptPath}'
                './${scriptPath}'
            """
        } else {
            powershell label: 'Rollback do PDV (Windows)', script: """
                \$ErrorActionPreference = 'Stop'
                & './${scriptPath}'
            """
        }
    }

    echo '=============================================================='
    echo '[rollbackPdv] ROLLBACK CONCLUIDO. A loja voltou ao estado anterior.'
    echo '[rollbackPdv] Verifique o log acima para confirmar a versao restaurada.'
    echo '=============================================================='
}
