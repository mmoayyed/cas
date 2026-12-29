const CAS_FEATURES = [];

/**
 * The pending read of the features CAS offers, shared so that the features are read once.
 */
class PalantirCasFeatures {
    static request = null;
}

/**
 * Read the feature catalog, once.
 *
 * The dashboard cannot decide which tabs to show until this resolves, so a failed request resolves
 * with an empty catalog rather than leaving the promise pending and the dashboard hidden. Repeat
 * callers share the first request.
 *
 * @returns {Promise<string[]>} the enabled CAS feature names
 */
async function fetchCasFeatures() {
    if (!CasActuatorEndpoints.casFeatures() || CAS_FEATURES.length > 0) {
        return CAS_FEATURES;
    }
    if (!PalantirCasFeatures.request) {
        PalantirCasFeatures.request = new Promise(resolve => {
            $.get(CasActuatorEndpoints.casFeatures(), response => {
                for (const element of response) {
                    CAS_FEATURES.push(element.trim().replace("CasFeatureModule.", ""));
                }
                resolve(CAS_FEATURES);
            }).fail((xhr, status, error) => {
                console.error("Unable to fetch the CAS feature catalog:", error);
                resolve(CAS_FEATURES);
            });
        });
    }
    return PalantirCasFeatures.request;
}
