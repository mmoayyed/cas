def run(final Object... args) {
    def (authentication, principal, registeredService, provider, logger, httpRequest) = args
    def required = principal.id != "bypassuser"
    logger.info("Multifactor authentication with ${provider.id} for ${principal.id} is required: ${required}")
    return required
}
