package com.lerchenflo.schneaggchatv3server

import com.lerchenflo.schneaggchatv3server.games.schneaggguess.SchneaggguessRegionService

/** The real region seed, loaded once for all tests: one copy per test fills the memory of the test process. */
internal val schneaggguessTestRegions: SchneaggguessRegionService by lazy { SchneaggguessRegionService() }
