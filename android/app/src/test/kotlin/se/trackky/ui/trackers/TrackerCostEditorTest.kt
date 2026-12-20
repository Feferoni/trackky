package se.trackky.ui.trackers

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.cost.CostFailure
import se.trackky.cost.FieldKind
import se.trackky.cost.FormulaEditing
import se.trackky.cost.FormulaItem
import se.trackky.cost.FormulaOp
import se.trackky.cost.group
import se.trackky.cost.op
import se.trackky.cost.ref
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h2000dp")
class TrackerCostEditorTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, emptyList())
    private var n = 0

    private fun TestScope.edit(): TrackerEditViewModel {
        val vm = TrackerEditViewModel(data, null, newId = { "f0000001-0000-4000-8000-%012d".format(++n) })
        backgroundScope.launch { vm.state.collect {} }
        return vm
    }

    private fun id(i: Int) = "f0000001-0000-4000-8000-%012d".format(i)

    /** A snus-like editor: money "Price" 46 and number "Pouches" 20. */
    private fun TestScope.snusEditor(): TrackerEditViewModel {
        val vm = edit()
        vm.setName("Snus")
        vm.addField()
        vm.setFieldName(id(1), "Price")
        vm.setFieldValue(id(1), "46")
        vm.addField()
        vm.setFieldName(id(2), "Pouches")
        vm.setFieldValue(id(2), "20")
        return vm
    }

    @Test
    fun onlyOneMoneyField() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            assertEquals(
                listOf(FieldKind.MONEY, FieldKind.NUMBER),
                vm.state.value.fields
                    .map { it.kind },
            )
            vm.setFieldKind(id(2), FieldKind.MONEY) // refused
            assertEquals(
                FieldKind.NUMBER,
                vm.state.value.fields[1]
                    .kind,
            )
            vm.addField(FieldKind.MONEY) // becomes a number
            assertEquals(
                FieldKind.NUMBER,
                vm.state.value.fields[2]
                    .kind,
            )
            assertTrue(vm.state.value.hasMoneyField)
        }

    @Test
    fun atMostTenFields() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            repeat(12) { vm.addField() }
            assertEquals(10, vm.state.value.fields.size)
            assertFalse(vm.state.value.canAddField)
        }

    @Test
    fun fieldValidation_blocksSave() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            assertTrue(vm.state.value.canSave)
            vm.setFieldValue(id(1), "4x6")
            assertFalse(vm.state.value.canSave)
            assertTrue(
                vm.state.value.fields[0]
                    .valueInvalid,
            )
            vm.setFieldValue(id(1), "46,50") // a comma is fine
            assertTrue(vm.state.value.canSave)
            vm.setFieldName(id(2), "price") // same name as field 1, case-insensitive
            assertFalse(vm.state.value.canSave)
            vm.setFieldName(id(2), "Pouches")
            vm.moveField(id(2), -1)
            assertEquals(
                listOf(id(2), id(1)),
                vm.state.value.fields
                    .map { it.id },
            )
        }

    @Test
    fun formula_liveStateAndSaving() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(1)))
            vm.addOperator(emptyList(), FormulaOp.DIV)
            assertTrue(vm.state.value.costProblem != null) // ends in an operator
            assertFalse(vm.state.value.canSave)
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(2)))
            assertNull(vm.state.value.costProblem)
            assertTrue(vm.state.value.canSave)
            vm.save()
            val saved = data.trackerList.value.single()
            assertEquals(group(ref(id(1)), op(FormulaOp.DIV), ref(id(2))), saved.costFormula)
            assertEquals("46", saved.fields[0].value)
        }

    @Test
    fun divisionByAZeroField_namesTheChipAtFault() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(1)))
            vm.addOperator(emptyList(), FormulaOp.DIV)
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(2)))
            vm.setFieldValue(id(2), "0")
            val p = vm.state.value.costProblem as CostProblem.Failed
            assertEquals(CostFailure.DIVISION_BY_ZERO, p.reason)
            assertEquals("Pouches", p.chip)
            assertFalse(vm.state.value.canSave)
            vm.setFieldValue(id(2), "")
            assertEquals(CostFailure.EMPTY_VALUE, (vm.state.value.costProblem as CostProblem.Failed).reason)
        }

    @Test
    fun deletingAReferencedField_asksFirst_thenLeavesAMissingChipThatBlocksSaving() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(1)))
            vm.addOperator(emptyList(), FormulaOp.DIV)
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(2)))
            vm.removeField(id(2))
            assertEquals(2, vm.state.value.fields.size) // not yet
            assertEquals(
                id(2),
                vm.state.value.pendingFieldDelete
                    ?.id,
            )
            vm.cancelFieldDelete()
            assertEquals(2, vm.state.value.fields.size)
            vm.removeField(id(2))
            vm.confirmFieldDelete()
            assertEquals(1, vm.state.value.fields.size)
            assertEquals(3, vm.state.value.formula.items.size) // the chips stay
            assertEquals(CostFailure.MISSING_FIELD, (vm.state.value.costProblem as CostProblem.Failed).reason)
            assertFalse(vm.state.value.canSave)
            vm.replaceChip(emptyList(), 2, FormulaItem.Const("20"))
            assertTrue(vm.state.value.canSave)
        }

    @Test
    fun deletingAnUnusedField_needsNoQuestion() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            vm.removeField(id(2))
            assertEquals(1, vm.state.value.fields.size)
            assertNull(vm.state.value.pendingFieldDelete)
        }

    @Test
    fun brackets_addAndRemoveKeepTheRest() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(1)))
            vm.addOperator(emptyList(), FormulaOp.DIV)
            vm.addBracket(emptyList())
            assertTrue(vm.state.value.costProblem != null) // empty bracket
            vm.addOperand(listOf(2), FormulaItem.FieldRef(id(2)))
            vm.addOperator(listOf(2), FormulaOp.SUB)
            vm.addOperand(listOf(2), FormulaItem.Const("2"))
            assertNull(vm.state.value.costProblem)
            vm.removeChip(emptyList(), 2) // the whole bracket and the operator before it
            assertEquals(group(ref(id(1))), vm.state.value.formula)
            assertTrue(FormulaEditing.isComplete(vm.state.value.formula))
            vm.clearFormula()
            assertTrue(
                vm.state.value.formula.items
                    .isEmpty(),
            )
        }

    @Test
    fun theBuilder_buildsALiveLineWithBrackets_throughTheScreen() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            compose.setContent { TrackkyTheme { TrackerEditRoute(vm, onDone = {}) } }
            compose.onNodeWithTag("add_bracket_root").performScrollTo().performClick()
            compose.onNodeWithTag("add_field_${id(1)}_0").performScrollTo().performClick()
            compose.onNodeWithTag("add_op_add_0").performScrollTo().performClick()
            vm.addOperand(listOf(0), FormulaItem.Const("2.5"))
            compose.onNodeWithTag("add_op_div_root").performScrollTo().performClick()
            compose.onNodeWithTag("add_field_${id(2)}_root").performScrollTo().performClick()
            compose.onNodeWithTag("cost_live").assertTextContains("2.42", substring = true)
            // Long-press removes a chip: the last operand and its operator go.
            compose.onNodeWithTag("chip_root_2").performScrollTo().performTouchInput { longClick() }
            assertEquals(1, vm.state.value.formula.items.size)
        }

    @Test
    fun aMissingFieldChip_isShownRed_andCanBeReplacedFromTheDialog() =
        runTest(mainRule.dispatcher) {
            val vm = snusEditor()
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(1)))
            vm.addOperator(emptyList(), FormulaOp.MUL)
            vm.addOperand(emptyList(), FormulaItem.FieldRef(id(2)))
            vm.removeField(id(2))
            vm.confirmFieldDelete()
            compose.setContent { TrackkyTheme { TrackerEditRoute(vm, onDone = {}) } }
            compose.onNodeWithTag("cost_problem").performScrollTo().assertExists()
            compose.onNodeWithTag("chip_root_2").performScrollTo().performClick()
            compose.onNodeWithTag("edit_field_${id(1)}").performClick()
            assertEquals(group(ref(id(1)), op(FormulaOp.MUL), ref(id(1))), vm.state.value.formula)
        }
}
