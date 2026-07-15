package com.epam.edgefabric.cache_node_service.model.lru;

import lombok.Getter;

/**
 Doubly linked list for maintaining LRU order.
 Head = most recently used, Tail = least recently used.
 All operations are O(1).
 */

@Getter
public class DoublyLinkedList {
    private Node head;
    private Node tail;

    public DoublyLinkedList() {
        this.head = null;
        this.tail = null;
    }

    public void addToHead(Node node) {
        if (node == null) return;

        node.setPrev(null);
        node.setNext(head);

        if (head != null) {
            head.setPrev(node);
        } else {
            tail = node; // first node
        }

        head = node;
    }

    public void moveToHead(Node node) {
        if (node == null || node == head) return;

        // Remove node from its current position
        if (node.getPrev() != null) {
            node.getPrev().setNext(node.getNext());
        }
        if (node.getNext() != null) {
            node.getNext().setPrev(node.getPrev());
        } else {
            tail = node.getPrev(); // node was tail
        }

        // Add to head
        node.setPrev(null);
        node.setNext(head);

        if (head != null) {
            head.setPrev(node);
        }

        head = node;
    }

    public void removeNode(Node node) {
        if (node == null) return;

        if (node.getPrev() != null) {
            node.getPrev().setNext(node.getNext());
        } else {
            head = node.getNext();
        }

        if (node.getNext() != null) {
            node.getNext().setPrev(node.getPrev());
        } else {
            tail = node.getPrev();
        }
    }

    public Node removeTail() {
        if (tail == null) return null;

        Node oldTail = tail;
        removeNode(oldTail);
        return oldTail;
    }

    public boolean isEmpty() {
        return head == null;
    }

}
