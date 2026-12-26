// Copyright 2026 Sandscale, Inc.
// SPDX-License-Identifier: Apache-2.0

package dev.sandscale.ide.ui

import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.table.AbstractTableModel

class Column<T>(val title: String, val width: Int, val value: (T) -> String)

/** A row action: a toolbar button enabled for the selected row when [enabled] says so. */
class RowAction<T>(val label: String, val tooltip: String, val enabled: (T) -> Boolean = { true }, val run: (T) -> Unit)

/**
 * One list of the tool window: a toolbar of actions on the selected row, the table and, below it,
 * the selected row's details. Loading runs through the [UiHost]; a failure shows the server's
 * message in place of the rows.
 */
class ResourceTab<T>(
    private val host: UiHost,
    private val what: String,
    private val columns: List<Column<T>>,
    private val key: (T) -> String,
    private val load: () -> List<T>,
    private val actions: List<RowAction<T>>,
    private val globalActions: List<Pair<String, () -> Unit>> = emptyList(),
    private val details: ((T) -> JComponent)? = null,
    private val emptyText: String,
) : JPanel(BorderLayout()) {
    private var rows: List<T> = emptyList()
    private val model = object : AbstractTableModel() {
        override fun getRowCount() = rows.size
        override fun getColumnCount() = columns.size
        override fun getColumnName(c: Int) = columns[c].title
        override fun getValueAt(r: Int, c: Int): Any = columns[c].value(rows[r])
    }
    val table = JTable(model)
    private val buttons = actions.map { a -> JButton(a.label).also { it.toolTipText = a.tooltip; it.isEnabled = false } }
    private val message = JLabel("", SwingConstants.CENTER)
    private val center = JPanel(BorderLayout())
    private val detailHolder = JPanel(BorderLayout())
    private val split = JSplitPane(JSplitPane.VERTICAL_SPLIT)

    init {
        table.selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
        table.fillsViewportHeight = true
        table.setShowGrid(false)
        table.rowHeight = 24
        table.autoCreateRowSorter = false
        columns.forEachIndexed { i, c -> table.columnModel.getColumn(i).preferredWidth = c.width }
        table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) selectionChanged() }

        val bar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2))
        buttons.forEachIndexed { i, b ->
            b.addActionListener { selected()?.let { r -> actions[i].run(r) } }
            bar.add(b)
        }
        globalActions.forEach { (label, run) -> bar.add(JButton(label).also { it.addActionListener { run() } }) }
        bar.add(JButton("Refresh").also { it.addActionListener { reload() } })
        add(bar, BorderLayout.NORTH)

        message.border = BorderFactory.createEmptyBorder(24, 12, 24, 12)
        center.add(scroll(), BorderLayout.CENTER)
        if (details != null) {
            split.topComponent = center
            split.bottomComponent = detailHolder
            split.resizeWeight = 0.45
            split.border = null
            add(split, BorderLayout.CENTER)
        } else {
            add(center, BorderLayout.CENTER)
        }
    }

    /** The table in a scroll pane with its header set explicitly (drawn also where the pane was never shown). */
    private fun scroll() = JScrollPane(table).also { it.setColumnHeaderView(table.tableHeader) }

    fun selected(): T? = table.selectedRow.takeIf { it >= 0 && it < rows.size }?.let { rows[it] }

    fun select(index: Int) {
        if (index in rows.indices) table.selectionModel.setSelectionInterval(index, index)
    }

    val items: List<T> get() = rows

    private fun selectionChanged() {
        val r = selected()
        buttons.forEachIndexed { i, b -> b.isEnabled = r != null && actions[i].enabled(r) }
        detailHolder.removeAll()
        if (r != null && details != null) detailHolder.add(details.invoke(r), BorderLayout.CENTER)
        detailHolder.revalidate()
        detailHolder.repaint()
    }

    fun reload() {
        val keep = selected()
        host.background("Loading $what", load) { result ->
            result.onSuccess { list ->
                rows = list
                model.fireTableDataChanged()
                showTable(if (list.isEmpty()) emptyText else null)
                val again = keep?.let { k -> list.indexOfFirst { key(it) == key(k) } } ?: -1
                if (again >= 0) select(again) else selectionChanged()
            }.onFailure { e ->
                rows = emptyList()
                model.fireTableDataChanged()
                showTable(e.userMessage())
                selectionChanged()
            }
        }
    }

    private fun showTable(text: String?) {
        center.removeAll()
        if (text == null) {
            center.add(scroll(), BorderLayout.CENTER)
        } else {
            message.text = "<html><div style='text-align:center'>${esc(text)}</div></html>"
            center.add(message, BorderLayout.CENTER)
        }
        center.revalidate()
        center.repaint()
    }
}

fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
