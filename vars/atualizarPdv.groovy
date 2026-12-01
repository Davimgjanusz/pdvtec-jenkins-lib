import br.com.pdvtec.PdvValidator

/**
 * Step `atualizarPdv`: aplica a versao informada do pacote no PDV do agente.
 *
 * Pressupoe que `backupPdv` ja rodou com sucesso: este step altera o
 * diretorio de instalacao e, sem backup previo, nao ha rollback possivel.
 *
 * Decisoes de CPS e seguranca aplicadas aqui:
 *  - Apenas String e int atravessam o step assincrono, nada nao serializavel.
 *  - A versao vai ao script por `PDV_TARGET_VERSION` (via `withEnv`), nunca
 *    interpolada diretamente na linha de comando.
 *  - Nenhum parsing de arquivo ou chamada HTTP acontece no Controller.
 */
def call(Map config = [:]) {

    // --- Leitura e validacao dos parametros -------------------------------
    String versao = config.versao as String
    String sistema = PdvValidator.normalizarSistema((config.sistema ?: 'linux') as String)

    PdvValidator.validarConfiguracao([versao: versao, sistema: sistema])

    String scriptPath = (config.scriptPath ?: PdvValidator.caminhoPadrao('atualizar', sistema)) as String
    if (!PdvValidator.isCaminhoScriptValido(scriptPath)) {
        error "atualizarPdv: caminho de script invalido: '${scriptPath}'."
    }

    int timeoutSegundos = (config.timeoutSegundos ?: 300) as int

    echo "[atualizarPdv] Aplicando a versao ${versao} (sistema=${sistema}, timeout=${timeoutSegundos}s)."

    // --- Execucao no agente ------------------------------------------------
    timeout(time: timeoutSegundos, unit: 'SECONDS') {
        withEnv(["PDV_TARGET_VERSION=${versao}"]) {
            if (sistema == 'linux') {
                sh label: 'Atualizacao do PDV (Linux)', script: """
                    set -eu
                    chmod +x '${scriptPath}'
                    './${scriptPath}' "\$PDV_TARGET_VERSION"
                """
            } else {
                powershell label: 'Atualizacao do PDV (Windows)', script: """
                    \$ErrorActionPreference = 'Stop'
                    & './${scriptPath}' -Versao \$env:PDV_TARGET_VERSION
                """
            }
        }
    }

    echo "[atualizarPdv] Versao ${versao} aplicada. Valide com healthcheckPdv antes de considerar concluido."
}
