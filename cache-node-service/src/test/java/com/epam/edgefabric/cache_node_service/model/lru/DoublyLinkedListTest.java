package com.epam.edgefabric.cache_node_service.model.lru;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DoublyLinkedListTest {

    private DoublyLinkedList list;

    @BeforeEach
    void setUp() {
        list = new DoublyLinkedList();
    }

    private Node node(String key) {
        return new Node(key, 10L);
    }

    // -------------------- addToHead --------------------

    @Test
    void testAddToHead_FirstNode() {
        Node node = node("A");

        list.addToHead(node);

        assertEquals(node, list.getHead());
        assertEquals(node, list.getTail());
        assertFalse(list.isEmpty());
    }

    @Test
    void testAddToHead_MultipleNodes() {
        Node node1 = node("A");
        Node node2 = node("B");

        list.addToHead(node1);
        list.addToHead(node2);

        assertEquals(node2, list.getHead());
        assertEquals(node1, list.getTail());
        assertEquals(node1, node2.getNext());
        assertEquals(node2, node1.getPrev());
    }

    @Test
    void testAddToHead_NullNode() {
        list.addToHead(null);
        assertTrue(list.isEmpty());
    }

    // -------------------- moveToHead --------------------

    @Test
    void testMoveToHead_MiddleNode() {
        Node a = node("A");
        Node b = node("B");
        Node c = node("C");

        list.addToHead(a);
        list.addToHead(b);
        list.addToHead(c); // C B A

        list.moveToHead(b); // B C A

        assertEquals(b, list.getHead());
        assertEquals(a, list.getTail());
    }

    @Test
    void testMoveToHead_TailNode() {
        Node a = node("A");
        Node b = node("B");

        list.addToHead(a);
        list.addToHead(b); // B A

        list.moveToHead(a); // A B

        assertEquals(a, list.getHead());
        assertEquals(b, list.getTail());
    }

    @Test
    void testMoveToHead_AlreadyHead() {
        Node a = node("A");
        list.addToHead(a);

        list.moveToHead(a);

        assertEquals(a, list.getHead());
        assertEquals(a, list.getTail());
    }

    @Test
    void testMoveToHead_NullNode() {
        assertDoesNotThrow(() -> list.moveToHead(null));
    }

    // -------------------- removeNode --------------------

    @Test
    void testRemoveNode_Head() {
        Node a = node("A");
        Node b = node("B");

        list.addToHead(a);
        list.addToHead(b); // B A

        list.removeNode(b);

        assertEquals(a, list.getHead());
        assertEquals(a, list.getTail());
    }

    @Test
    void testRemoveNode_Tail() {
        Node a = node("A");
        Node b = node("B");

        list.addToHead(a);
        list.addToHead(b); // B A

        list.removeNode(a);

        assertEquals(b, list.getHead());
        assertEquals(b, list.getTail());
    }

    @Test
    void testRemoveNode_Middle() {
        Node a = node("A");
        Node b = node("B");
        Node c = node("C");

        list.addToHead(a);
        list.addToHead(b);
        list.addToHead(c); // C B A

        list.removeNode(b);

        assertEquals(c, list.getHead());
        assertEquals(a, list.getTail());
        assertNull(c.getPrev());
        assertNull(a.getNext());
    }

    @Test
    void testRemoveNode_Null() {
        assertDoesNotThrow(() -> list.removeNode(null));
    }

    // -------------------- removeTail --------------------

    @Test
    void testRemoveTail_SingleNode() {
        Node a = node("A");
        list.addToHead(a);

        Node removed = list.removeTail();

        assertEquals(a, removed);
        assertTrue(list.isEmpty());
    }

    @Test
    void testRemoveTail_MultipleNodes() {
        Node a = node("A");
        Node b = node("B");

        list.addToHead(a);
        list.addToHead(b); // B A

        Node removed = list.removeTail();

        assertEquals(a, removed);
        assertEquals(b, list.getHead());
        assertEquals(b, list.getTail());
    }

    @Test
    void testRemoveTail_EmptyList() {
        assertNull(list.removeTail());
    }

    // -------------------- isEmpty --------------------

    @Test
    void testIsEmpty_True() {
        assertTrue(list.isEmpty());
    }

    @Test
    void testIsEmpty_False() {
        list.addToHead(node("A"));
        assertFalse(list.isEmpty());
    }
}