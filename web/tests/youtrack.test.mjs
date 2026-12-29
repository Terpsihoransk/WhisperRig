import test from 'node:test'
import assert from 'node:assert/strict'
import { pickInitialBoardId } from '../src/youtrackBoard.ts'

const boards = [
  { id: 'b1', name: 'spending_tracker', projects: [{ id: 'p1', name: 'Spending Tracker', short_name: 'SPT' }], columns: [] },
  { id: 'b2', name: 'WhisperRig', projects: [{ id: 'p2', name: 'WhisperRig', short_name: 'WR' }], columns: [] },
]

test('выбранная доска запоминается и открывается после перезагрузки', () => {
  assert.equal(pickInitialBoardId(boards, 'b2', 'kate'), 'b2')
  assert.equal(pickInitialBoardId(boards, 'stale', 'kate'), 'b1')
})

test('первый вход без сохранённой доски предпочитает проект пользователя, иначе первую', () => {
  assert.equal(pickInitialBoardId(boards, null, 'WhisperRig'), 'b2')
  assert.equal(pickInitialBoardId(boards, null, 'kate'), 'b1')
  assert.equal(pickInitialBoardId([], null, 'kate'), '')
})
