package org.samesame.notes.cloud.deployer.jvm

import org.samesame.notes.cloud.deployer.api.DeployRandom
import org.samesame.notes.cloud.deployer.cloudflare.JvmDeployRandom
import java.security.SecureRandom

/**
 * Cryptographically strong [DeployRandom] for the JVM CLI, delegating to [JvmDeployRandom].
 */
class SecureDeployRandom(rng: SecureRandom = SecureRandom()) : DeployRandom by JvmDeployRandom(rng)
