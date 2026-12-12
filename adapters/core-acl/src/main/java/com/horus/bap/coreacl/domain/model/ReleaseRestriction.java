package com.horus.bap.coreacl.domain.model;

/**
 * Who or what may release a lien (capability matrix row 8). The core checks that the release names the restriction the
 * lien was placed with; how the caller proves it (a step-up, a branch visit) is the caller's business.
 */
public enum ReleaseRestriction {
    STEP_UP, BRANCH, CORE_OPERATOR
}
