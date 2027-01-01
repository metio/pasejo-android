// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.GrantView
import wtf.metio.pasejo.core.MemberView
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.PendingDevice
import wtf.metio.pasejo.core.StoreGrants
import wtf.metio.pasejo.core.StoreRoleKind
import wtf.metio.pasejo.core.TeamView

/** How the organization screen names and marks what the core's view carries. */
class OrganizationTest {
    private val labels = mapOf("s1" to "Team")

    private fun shaped(view: wtf.metio.pasejo.core.OrgAdminView = orgView(), self: String = "device-1", now: Long = 600) =
        organizationOf(view, labels, self, now)

    @Test
    fun namesFallBackFromNameToEmailToShortId() {
        val view = orgView().copy(
            members = orgView().members + MemberView("user-machine-123456", OrgRole.MEMBER, "", "", machine = true, devices = emptyList(), teams = emptyList()),
            teams = listOf(TeamView("team-ops", "Ops", listOf("user-alice", "user-bob", "user-gone-123456")), TeamView("team-unnamed-1", "", emptyList())),
            pending = listOf(PendingDevice("device-3", "user-new-1234567", "", "", "", "EEEE", approvalCode = "", member = false, requested = 700u, attestation = null, automatic = false)),
        )
        val org = shaped(view)
        assertEquals(listOf("Alice", "bob@example.com", "user-mac"), org.members.map { it.name })
        assertTrue(org.members.last().machine)
        assertEquals(listOf("Alice", "bob@example.com", "user-gon"), org.teams.first().members)
        assertEquals("team-unn", org.teams.last().name)
        assertEquals(OrgPending("device-3", "device-3", "user-new", "EEEE", 700, thisPhone = false), org.pending.single())
        assertEquals(listOf("Pixel", "device-2"), org.devices.map { it.label })
        assertEquals(listOf("Alice", "bob@example.com"), org.devices.map { it.owner })
        assertEquals("bob@example.com", org.stores.first().grants.last().holder)
    }

    @Test
    fun pendingOwnersFallBackFromNameToEmailToShortId() {
        fun pending(name: String, email: String) =
            PendingDevice("device-3", "user-new-1234567", email, name, "Laptop", "EEEE", approvalCode = "", member = false, requested = 700u, attestation = null, automatic = false)
        val view = orgView().copy(pending = listOf(pending("Carol", "carol@example.com"), pending("", "carol@example.com"), pending("", "")))
        assertEquals(listOf("Carol", "carol@example.com", "user-new"), shaped(view).pending.map { it.owner })
    }

    @Test
    fun ownersAndHoldersWithoutANameShowTheirShortId() {
        val nameless = MemberView("user-nameless-1", OrgRole.MEMBER, "", "", machine = false, devices = emptyList(), teams = emptyList())
        val device = orgView().devices.first()
        val users = listOf("user-alice", "user-bob", "user-nameless-1", "user-gone-123456")
        val view = orgView().copy(
            members = orgView().members + nameless,
            devices = users.map { device.copy(user = it) },
            stores = listOf(StoreGrants("s1", 1u, users.map { GrantView(GrantHolder.User(it), StoreRoleKind.READER, null) })),
        )
        val names = listOf("Alice", "bob@example.com", "user-nam", "user-gon")
        val org = shaped(view)
        assertEquals(names, org.devices.map { it.owner })
        assertEquals(names, org.stores.single().grants.map { it.holder })
    }

    @Test
    fun aTimeBeyondLongStaysInTheFuture() {
        val view = orgView().copy(stores = listOf(StoreGrants("s1", 1u, listOf(GrantView(GrantHolder.User("user-bob"), StoreRoleKind.READER, ULong.MAX_VALUE)))))
        val grant = shaped(view).stores.single().grants.single()
        assertEquals(Long.MAX_VALUE, grant.expires)
        assertFalse(grant.expired)
    }

    @Test
    fun thisPhoneAndItsUserAreMarked() {
        val org = shaped()
        assertEquals(listOf(true, false), org.devices.map { it.thisPhone })
        assertEquals(listOf(true, false), org.members.map { it.you })
        assertEquals(listOf(true), org.teams.map { it.you })
        // Ops holds the team grant and Alice belongs to it; Bob's grant is his own.
        assertEquals(listOf(true, false), org.stores.first().grants.map { it.you })
        assertFalse(org.pending.single().thisPhone)
    }

    @Test
    fun aPhoneThatOnlyWaitsStillFindsItsUser() {
        val org = shaped(self = "device-3")
        assertTrue(org.pending.single().thisPhone)
        assertEquals(listOf(false, true), org.members.map { it.you })
        assertEquals(listOf(false, true), org.stores.first().grants.map { it.you })
        assertTrue(org.devices.none { it.thisPhone })
    }

    @Test
    fun storeLabelsComeFromTheOpenStores() {
        val org = shaped()
        assertEquals(OrgStore("s1", "Team", true, org.stores.first().grants), org.stores.first())
        assertEquals(OrgStore("s2", "s2", false, emptyList()), org.stores.last())
    }

    @Test
    fun grantsPastTheirEndAreMarkedExpired() {
        val view = orgView().copy(
            stores = listOf(
                StoreGrants(
                    "s1",
                    1u,
                    listOf(
                        GrantView(GrantHolder.User("user-alice"), StoreRoleKind.ADMIN, null),
                        GrantView(GrantHolder.User("user-alice"), StoreRoleKind.READER, 600u),
                        GrantView(GrantHolder.User("user-alice"), StoreRoleKind.WRITER, 1_767_225_600_000u),
                        GrantView(GrantHolder.Team("team-gone-12345"), StoreRoleKind.READER, null),
                    ),
                ),
            ),
        )
        val grants = shaped(view, now = 600).stores.single().grants
        assertEquals(listOf(null, 600L, 1_767_225_600_000L), grants.take(3).map { it.expires })
        assertEquals(listOf(false, true, false, false), grants.map { it.expired })
        assertEquals(OrgGrant("team-gone-12345", "team-gon", true, StoreRoleKind.READER, null, false, false), grants.last())
    }

    @Test
    fun memberDevicesResolveThroughTheActiveDevices() {
        val view = orgView().copy(
            members = listOf(MemberView("user-alice", OrgRole.ADMIN, "", "Alice", false, listOf("device-1", "device-revoked-1"), listOf("Ops"))),
        )
        val member = shaped(view).members.single()
        assertEquals(listOf("Pixel", "device-r"), member.devices)
        assertEquals(listOf("Ops"), member.teams)
    }

    @Test
    fun noWaitingDevicesGiveAnEmptyList() {
        assertTrue(shaped(orgView().copy(pending = emptyList())).pending.isEmpty())
    }

    @Test
    fun theViewersRoleIsTheOneOfThisPhonesUser() {
        assertEquals(OrgRole.ADMIN, shaped().role)
        assertTrue(shaped().admin)
        assertEquals(OrgRole.MEMBER, shaped(self = "device-2").role)
        assertFalse(shaped(self = "device-2").admin)
        val unknown = shaped(self = "device-unknown")
        assertEquals(null, unknown.role)
        assertFalse(unknown.admin)
    }

    @Test
    fun signingAdminsAreTheAdminsWithADeviceThatIsNoPaperDevice() {
        fun admin(user: String) = MemberView(user, OrgRole.ADMIN, "", user, machine = false, devices = emptyList(), teams = emptyList())
        val phone = orgView().devices.first()
        fun count(vararg devices: wtf.metio.pasejo.core.DeviceView) = shaped(
            orgView().copy(members = listOf(admin("user-alice"), admin("user-carol")) + orgView().members.last(), devices = devices.toList()),
        ).signingAdmins.size
        assertEquals(1, count(phone))
        assertEquals("a second device of the same admin", 1, count(phone, phone.copy(device = "device-9")))
        assertEquals("a paper device", 1, count(phone, phone.copy(user = "user-carol", paper = true)))
        assertEquals("a member", 1, count(phone, phone.copy(user = "user-bob")))
        assertEquals(2, count(phone, phone.copy(user = "user-carol")))
    }

    @Test
    fun theRecoveryRecipientIsClassicOnlyWhenThereIsAClassicOne() {
        assertFalse(shaped(orgView().copy(recovery = null)).classicRecovery)
        assertFalse(shaped(orgView().copy(recovery = "age1pq1qqqq")).classicRecovery)
        assertTrue(shaped(orgView().copy(recovery = "age1qqqq")).classicRecovery)
        assertEquals(orgView().settings, shaped().settings)
    }

    @Test
    fun idsStandBesideTheNamesAndTheSettingsAreKept() {
        val view = orgView().let { it.copy(settings = it.settings.copy(twoAdmin = true), recovery = "age1x") }
        val org = shaped(view)
        assertEquals(listOf("user-alice", "user-bob"), org.devices.map { it.user })
        assertEquals(listOf("user-alice"), org.teams.single().memberIds)
        assertTrue(org.settings.twoAdmin)
        assertTrue(org.recovery)
        assertFalse(shaped(view.copy(recovery = null)).recovery)
        assertEquals(null, org.waitingProposals)
    }
}
