package dev.testingsuite.adapter

/**
 * A driver or stub written by `generate` from endpoints.yaml. It has a constructor `(Scenario, SuiteContext)` and
 * is injected into the fields of a test of that type, see [SuiteParticipants].
 *
 * A generated class covers a whole group of endpoints.yaml and holds one protocol object per point, so a group may
 * have any number of points: a REST client with several calls, a listener of several topics.
 */
public interface SuiteParticipant
