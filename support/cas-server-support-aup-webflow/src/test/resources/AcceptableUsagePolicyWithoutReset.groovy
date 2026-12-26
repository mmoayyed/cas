import org.apereo.cas.aup.AcceptableUsagePolicyStatus

AcceptableUsagePolicyStatus verify(Object[] args) {
    def request = args[0]
    def applicationContext = args[1]
    def principal = args[2]
    def logger = args[3]
    return AcceptableUsagePolicyStatus.denied(principal)
}

def submit(Object[] args) {
    return true
}
